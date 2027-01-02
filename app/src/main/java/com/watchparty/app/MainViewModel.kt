package com.watchparty.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.watchparty.app.core.chat.ChatControlEvent
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.MessageStatus
import com.watchparty.app.core.db.CallDirection
import com.watchparty.app.core.db.CallLogRecord
import com.watchparty.app.core.db.RoomMetaRecord
import com.watchparty.app.core.db.StarredMessageRecord
import com.watchparty.app.core.db.WatchPartyDb
import com.watchparty.app.core.dj.QueueAdvance
import com.watchparty.app.core.drive.DriveFileItem
import com.watchparty.app.core.drive.DriveFilter
import com.watchparty.app.core.drive.DriveUiState
import com.watchparty.app.core.drive.GoogleDriveManager
import com.watchparty.app.core.voice.AgoraDataPacket
import com.watchparty.app.core.voice.AgoraDataSyncCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed interface Screen {
    object Home : Screen
    object Admin : Screen
    data class Room(val code: String, val name: String, val title: String = "Watch Party") : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val appContext = app.applicationContext
    private val localDb = WatchPartyDb.get(appContext)

    val savedNameFlow: StateFlow<String> = AppSettingsStore.savedNameFlow
    val settingsLoadedFlow: StateFlow<Boolean> = AppSettingsStore.loadedFlow
    val themeModeFlow: StateFlow<Int> = AppSettingsStore.themeModeFlow
    val chatWallpaperIdFlow: StateFlow<Int> = AppSettingsStore.chatWallpaperIdFlow
    val appLockEnabledFlow: StateFlow<Boolean> = AppSettingsStore.appLockEnabledFlow
    val appLockTimeoutSecFlow: StateFlow<Int> = AppSettingsStore.appLockTimeoutSecFlow
    val readReceiptsEnabledFlow: StateFlow<Boolean> = AppSettingsStore.readReceiptsEnabledFlow
    val typingIndicatorsEnabledFlow: StateFlow<Boolean> = AppSettingsStore.typingIndicatorsEnabledFlow
    val shareCallStatusEnabledFlow: StateFlow<Boolean> = AppSettingsStore.shareCallStatusEnabledFlow
    val inviteRingtoneEnabledFlow: StateFlow<Boolean> = AppSettingsStore.inviteRingtoneEnabledFlow
    val appLanguageFlow: StateFlow<String> = AppSettingsStore.appLanguageFlow
    val fcmStatusFlow: StateFlow<String> = com.watchparty.app.core.push.FcmTokenManager.statusFlow
    val groupRooms: StateFlow<List<com.watchparty.app.core.db.GroupRoomRecord>> =
        com.watchparty.app.core.sync.GroupRoomManager.groupsFlow
    val groupCloudStatusFlow: StateFlow<String> = com.watchparty.app.core.sync.GroupRoomManager.cloudStatusFlow
    val dbRevisionFlow: StateFlow<Long> = WatchPartyDb.revisionFlow
    val driveState: StateFlow<DriveUiState> = GoogleDriveManager.state

    private val _outboxPendingCount = MutableStateFlow(0)
    val outboxPendingCount: StateFlow<Int> = _outboxPendingCount.asStateFlow()

    private val _peerTypingName = MutableStateFlow("")
    val peerTypingName: StateFlow<String> = _peerTypingName.asStateFlow()

    private val _roomMetaMap = MutableStateFlow<Map<String, RoomMetaRecord>>(emptyMap())
    val roomMetaMap: StateFlow<Map<String, RoomMetaRecord>> = _roomMetaMap.asStateFlow()

    private val _callLogs = MutableStateFlow<List<CallLogRecord>>(emptyList())
    val callLogs: StateFlow<List<CallLogRecord>> = _callLogs.asStateFlow()

    private val _starredMessages = MutableStateFlow<List<StarredMessageRecord>>(emptyList())
    val starredMessages: StateFlow<List<StarredMessageRecord>> = _starredMessages.asStateFlow()

    private var typingClearJob: Job? = null
    private var lastTypingSentAtMs = 0L
    private var lastTypingSentState = false
    private var lastReadAckSentTs = 0L
    @Volatile private var activeCallLogId = 0L
    @Volatile private var activeCallStartedMs = 0L
    @Volatile private var activeCallGen = 0L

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

    /** Tracks which resolved videoIds originated from Spotify so UI & audio presets switch automatically. */
    private val _spotifyVideoIds = MutableStateFlow<Set<String>>(emptySet())
    val spotifyVideoIds: StateFlow<Set<String>> = _spotifyVideoIds.asStateFlow()

    /** YouTube Up-Next / Recommended videos prefetched for the currently playing video. */
    private val _relatedVideos = MutableStateFlow<List<YoutubeResolver.RelatedVideo>>(emptyList())
    val relatedVideos: StateFlow<List<YoutubeResolver.RelatedVideo>> = _relatedVideos.asStateFlow()

    /** Synced music volume (0.0..1.0) shared between both devices in the room. */
    private val _musicVolume = MutableStateFlow(1.0f)
    val musicVolume: StateFlow<Float> = _musicVolume.asStateFlow()

    /** Synced room crossfade settings (mode, seconds, djMixStyle) shared between both devices. */
    private val _roomCrossfade = MutableStateFlow<Triple<Int, Int, Int>?>(null)
    val roomCrossfade: StateFlow<Triple<Int, Int, Int>?> = _roomCrossfade.asStateFlow()

    /** Synced Audio Mixer toggle preferences (autoDuck, volumeNorm, bluetoothMic) shared between devices. */
    private val _roomAudioPrefs = MutableStateFlow<Triple<Boolean, Boolean, Boolean>?>(null)
    val roomAudioPrefs: StateFlow<Triple<Boolean, Boolean, Boolean>?> = _roomAudioPrefs.asStateFlow()

    /** Message ID currently resolving a tapped song-history pill in chat, if any. */
    private val _loadingHistoryMsgId = MutableStateFlow<String?>(null)
    val loadingHistoryMsgId: StateFlow<String?> = _loadingHistoryMsgId.asStateFlow()

    val playerCmd = MutableSharedFlow<PlayerCmd>(extraBufferCapacity = 64)
    val peerJoined = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val reactions = MutableSharedFlow<ReactionEvent>(extraBufferCapacity = 32)

    private val googleSync = GoogleSyncManager(app.applicationContext)
    val googleAccount: StateFlow<GoogleAccountState> = googleSync.account
    val savedFriends: StateFlow<List<SavedFriendPair>> = googleSync.friends
    val incomingInvite: StateFlow<IncomingRoomInvite?> = googleSync.incomingInvite

    private val _openChatNonce = MutableStateFlow(0)
    val openChatNonce: StateFlow<Int> = _openChatNonce.asStateFlow()

    private val updateManager = AppUpdateManager(app.applicationContext)
    val updateState: StateFlow<AppUpdateState> = updateManager.state

    private val deviceTracker = DeviceInstallTracker(app.applicationContext)
    val installedDevicesState: StateFlow<InstalledDevicesState> = deviceTracker.state

    private val adminControls = AdminControlManager()
    val adminControlState: StateFlow<AdminControlState> = adminControls.state
    val dismissedBroadcastId: StateFlow<String> = AppSettingsStore.dismissedBroadcastIdFlow

    private var client: RoomClient? = null
    private var fastDataRoomCode: String = ""
    private var fastDataSender: ((String) -> Boolean)? = null
    private var fastPingMsProvider: (() -> Int)? = null
    var onRemoteDjPacket: ((AgoraDataPacket.Dj) -> Unit)? = null
    var onRemoteVoiceQualityPacket: ((String) -> Unit)? = null
    private val fastSeqFallback = AtomicLong(System.currentTimeMillis() * 10L)
    private var lastLiveVolumeFastAtMs = 0L
    private var nameSyncJob: Job? = null
    private var playlistLoadJob: Job? = null
    private var playlistQueueJob: Job? = null
    private var historyLoadJob: Job? = null
    private var relatedFetchJob: Job? = null
    private var relatedForVideoId: String = ""
    private val titleInFlight = Collections.synchronizedSet(HashSet<String>())
    private val titleToVideoHistory = ConcurrentHashMap<String, Pair<String, Long>>()

    // Per-launch identity so dual-app / cloned installs never collide.
    val clientId: String = UUID.randomUUID().toString()

    private val msgSeen = HashSet<String>()

    init {
        AppSettingsStore.init(appContext)
        refreshLocalDbSnapshots()
        viewModelScope.launch(Dispatchers.IO) {
            loadPersistedTitleHistory()
        }
        viewModelScope.launch {
            googleAccount.collect { acc ->
                if (acc.signedIn && acc.email.isNotBlank()) {
                    com.watchparty.app.core.push.FcmTokenManager.refreshAndSync(appContext)
                    com.watchparty.app.core.sync.GroupRoomManager.startListening(appContext, acc.email)
                    com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(appContext)
                    com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(appContext)
                    com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(appContext)
                    com.watchparty.app.core.keepalive.PresenceService.start(appContext)
                    com.watchparty.app.core.keepalive.PresenceService.syncAccountNow(appContext)
                    if (acc.uid.isNotBlank()) {
                        com.watchparty.app.core.voice.AdminLiveTalkManager.startListening(
                            context = appContext,
                            firestore = googleSync.firestore,
                            myUid = acc.uid,
                        )
                    }
                } else {
                    com.watchparty.app.core.sync.GroupRoomManager.stopListening()
                    com.watchparty.app.core.voice.AdminLiveTalkManager.stopListening()
                    com.watchparty.app.core.keepalive.PresenceService.syncAccountNow(appContext)
                }
            }
        }
        viewModelScope.launch {
            dbRevisionFlow.drop(1).collectLatest {
                delay(250L)
                refreshLocalDbSnapshots()
            }
        }
    }

    private suspend fun downloadMissingVoiceNotes(
        roomCode: String,
        roomTitle: String,
        friendEmail: String,
        msgs: List<ChatMsg>,
    ) {
        for (m in msgs) {
            val remoteUrl = m.voiceRemoteUrl
            val localMissing = m.voiceLocalPath.isNullOrBlank() || !java.io.File(m.voiceLocalPath).exists()
            if (!remoteUrl.isNullOrBlank() && localMissing) {
                val downloaded = com.watchparty.app.core.voice.VoiceNoteCloudSync
                    .downloadVoiceNoteIfNeeded(appContext, m.id, remoteUrl)
                if (downloaded != null) {
                    val patched = m.copy(voiceLocalPath = downloaded)
                    localDb.upsertMessages(roomCode, listOf(patched), roomTitle, friendEmail)
                    withContext(Dispatchers.Main) {
                        if (_activeRoom.value?.code == roomCode) {
                            _messages.update { list ->
                                list.map { if (it.id == m.id) it.copy(voiceLocalPath = downloaded) else it }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun addMessage(msg: ChatMsg) {
        addMessages(listOf(msg))
    }

    private fun addMessages(batch: List<ChatMsg>, persist: Boolean = true) {
        if (batch.isEmpty()) return
        val room = _activeRoom.value
        val toPersist = ArrayList<ChatMsg>()
        synchronized(msgSeen) {
            val fresh = ArrayList<ChatMsg>(batch.size)
            for (msg in batch) {
                if (msgSeen.add(msg.id)) {
                    fresh.add(msg)
                    if (msg.name != "System") toPersist.add(msg)
                }
            }
            if (fresh.isEmpty()) return
            val updated = (_messages.value + fresh)
                .distinctBy { it.id }
                .sortedBy { it.ts }
                .takeLast(300)
            _messages.value = updated
            if (msgSeen.size > 1000) {
                msgSeen.clear()
                updated.forEach { msgSeen.add(it.id) }
            }
        }
        if (persist && room != null && toPersist.isNotEmpty()) {
            val friendEmail = savedFriends.value.firstOrNull { it.roomCode == room.code }?.friendEmail.orEmpty()
            viewModelScope.launch(Dispatchers.IO) {
                localDb.upsertMessages(room.code, toPersist, room.title, friendEmail)
                refreshLocalDbSnapshots()
                downloadMissingVoiceNotes(room.code, room.title, friendEmail, toPersist)
            }
        }
    }

    fun refreshLocalDbSnapshots() {
        viewModelScope.launch(Dispatchers.IO) {
            val meta = localDb.loadAllRoomMeta()
            val logs = localDb.loadCallLogs(100)
            val starred = localDb.loadStarredMessages(limit = 100)
            val pendingOutbox = localDb.countPendingOutbox()
            _roomMetaMap.value = meta
            _callLogs.value = logs
            _starredMessages.value = starred
            _outboxPendingCount.value = pendingOutbox

            // Keep live message ticks in sync after background OutboxSyncWorker finishes.
            val active = _activeRoom.value
            val currentMsgs = _messages.value
            if (active != null && currentMsgs.any { it.status == MessageStatus.SENDING }) {
                val dbStatusById = localDb.loadMessages(active.code, 200)
                    .associate { it.id to it.status }
                if (dbStatusById.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (_activeRoom.value?.code == active.code) {
                            synchronized(msgSeen) {
                                _messages.update { list ->
                                    list.map { m ->
                                        val dbStatus = dbStatusById[m.id]
                                        if (m.status == MessageStatus.SENDING && dbStatus != null &&
                                            (dbStatus == MessageStatus.FAILED || statusRank(dbStatus) > statusRank(m.status))
                                        ) {
                                            m.copy(status = dbStatus)
                                        } else {
                                            m
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun statusRank(s: MessageStatus): Int = when (s) {
        MessageStatus.FAILED -> 0
        MessageStatus.SENDING -> 1
        MessageStatus.SENT -> 2
        MessageStatus.DELIVERED -> 3
        MessageStatus.READ -> 4
    }

    private fun handleControlEvent(
        roomCode: String,
        event: ChatControlEvent,
        senderUid: String,
        mine: Boolean,
    ) {
        when (event) {
            is ChatControlEvent.ReadAck -> {
                if (!mine && event.lastReadTs > 0L) {
                    synchronized(msgSeen) {
                        _messages.update { list ->
                            list.map { m ->
                                if (m.mine && m.ts <= event.lastReadTs && m.status != MessageStatus.READ) {
                                    m.copy(status = MessageStatus.READ)
                                } else {
                                    m
                                }
                            }
                        }
                    }
                    viewModelScope.launch(Dispatchers.IO) {
                        localDb.markOutgoingReadUpTo(roomCode, event.lastReadTs)
                        refreshLocalDbSnapshots()
                    }
                }
            }
            is ChatControlEvent.Reaction -> {
                val actor = if (mine) "me" else (senderUid.ifBlank { "peer" })
                synchronized(msgSeen) {
                    _messages.update { list ->
                        list.map { m ->
                            if (m.id != event.targetMsgId) m
                            else {
                                val next = LinkedHashMap<String, List<String>>()
                                m.reactions.forEach { (e, users) ->
                                    val filtered = users.filterNot { it == actor }
                                    if (filtered.isNotEmpty()) next[e] = filtered
                                }
                                if (event.emoji.isNotBlank()) {
                                    val prevHad = m.reactions[event.emoji]?.contains(actor) == true
                                    if (!prevHad) {
                                        next[event.emoji] = (next[event.emoji].orEmpty() + actor).distinct()
                                    }
                                }
                                m.copy(reactions = next)
                            }
                        }
                    }
                }
                viewModelScope.launch(Dispatchers.IO) {
                    localDb.applyMessageReaction(roomCode, event.targetMsgId, actor, event.emoji)
                }
            }
            is ChatControlEvent.Edit -> {
                var authorized = false
                synchronized(msgSeen) {
                    _messages.update { list ->
                        list.map { m ->
                            val sameAuthor = (mine && m.mine) || (!mine && !m.mine && (m.senderUid.isBlank() || m.senderUid == senderUid))
                            if (m.id == event.targetMsgId && !m.deleted && sameAuthor) {
                                authorized = true
                                m.copy(text = event.newText, edited = true)
                            } else {
                                m
                            }
                        }
                    }
                }
                if (authorized) {
                    viewModelScope.launch(Dispatchers.IO) {
                        localDb.applyMessageEdit(roomCode, event.targetMsgId, event.newText)
                        refreshLocalDbSnapshots()
                    }
                }
            }
            is ChatControlEvent.Delete -> {
                var authorized = false
                synchronized(msgSeen) {
                    _messages.update { list ->
                        list.map { m ->
                            val sameAuthor = (mine && m.mine) || (!mine && !m.mine && (m.senderUid.isBlank() || m.senderUid == senderUid))
                            if (m.id == event.targetMsgId && sameAuthor) {
                                authorized = true
                                m.copy(
                                    text = ChatProtocol.DELETED_PLACEHOLDER,
                                    deleted = true,
                                    reactions = emptyMap(),
                                )
                            } else {
                                m
                            }
                        }
                    }
                }
                if (authorized) {
                    viewModelScope.launch(Dispatchers.IO) {
                        localDb.applyMessageDeleted(roomCode, event.targetMsgId)
                        refreshLocalDbSnapshots()
                    }
                }
            }
            is ChatControlEvent.Typing -> {
                if (!mine) {
                    typingClearJob?.cancel()
                    if (event.isTyping) {
                        val label = _peers.value.firstOrNull { it.id != clientId }?.name?.ifBlank { "Friend" } ?: "Friend"
                        _peerTypingName.value = label
                        typingClearJob = viewModelScope.launch {
                            delay(5_500L)
                            _peerTypingName.value = ""
                        }
                    } else {
                        _peerTypingName.value = ""
                    }
                }
            }
        }
    }

    var savedName: String
        get() = AppSettingsStore.getSavedName(appContext)
        set(value) {
            AppSettingsStore.setSavedName(appContext, value)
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
        _videoTitles.update { current ->
            if (current[videoId] == clean) current else current + (videoId to clean)
        }
        rememberTitleForHistory(clean, videoId)
    }

    private fun normalizeHistoryTitle(raw: String): String =
        raw.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun rememberTitleForHistory(title: String, videoId: String) {
        val key = normalizeHistoryTitle(title)
        if (key.length < 2 || videoId.isBlank()) return
        val now = System.currentTimeMillis()
        titleToVideoHistory[key] = videoId to now
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val prefs = appContext.getSharedPreferences("wp_title_history", Context.MODE_PRIVATE)
                val all = prefs.all
                val editor = prefs.edit()
                if (all.size >= 150) {
                    all.entries
                        .sortedBy { (_, v) -> (v as? String)?.substringAfter('|', "0")?.toLongOrNull() ?: 0L }
                        .take(30)
                        .forEach { (k, _) -> editor.remove(k) }
                }
                editor.putString(key, "$videoId|$now").apply()
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadPersistedTitleHistory() {
        try {
            val prefs = appContext.getSharedPreferences("wp_title_history", Context.MODE_PRIVATE)
            prefs.all.forEach { (k, v) ->
                val raw = v as? String ?: return@forEach
                val vid = raw.substringBefore('|').trim()
                val ts = raw.substringAfter('|', "0").toLongOrNull() ?: 0L
                if (vid.isNotBlank() && k.isNotBlank()) {
                    titleToVideoHistory[k] = vid to ts
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun findCachedVideoIdByTitle(title: String, preferDrive: Boolean): String? {
        val needle = normalizeHistoryTitle(title)
        if (needle.length < 2) return null

        fun matches(candidateNorm: String): Boolean =
            candidateNorm == needle ||
                (needle.length >= 18 && candidateNorm.length >= 18 &&
                    (candidateNorm.startsWith(needle) || needle.startsWith(candidateNorm)))

        if (preferDrive) {
            GoogleDriveManager.state.value.files.firstOrNull { matches(normalizeHistoryTitle(it.name)) }
                ?.let { return GoogleDriveManager.driveVideoKey(it.id) }
        }

        // Prefer active room title cache (most recent insertion first via lastOrNull).
        _videoTitles.value.entries
            .lastOrNull { (_, v) -> matches(normalizeHistoryTitle(v)) }
            ?.key
            ?.let { return it }

        titleToVideoHistory[needle]?.first?.let { return it }
        titleToVideoHistory.entries
            .filter { (k, _) -> matches(k) }
            .maxByOrNull { (_, v) -> v.second }
            ?.value
            ?.first
            ?.let { return it }

        return null
    }

    fun markSpotifyVideo(videoId: String) {
        val clean = videoId.trim()
        if (clean.isBlank()) return
        _spotifyVideoIds.update { if (clean in it) it else it + clean }
    }

    fun markSpotifyVideos(videoIds: Collection<String>) {
        val clean = videoIds.map { it.trim() }.filter { it.isNotBlank() }
        if (clean.isEmpty()) return
        _spotifyVideoIds.update { it + clean }
    }

    fun markYoutubeVideo(videoId: String) {
        val clean = videoId.trim()
        if (clean.isBlank()) return
        _spotifyVideoIds.update { if (clean in it) it - clean else it }
    }

    fun markYoutubeVideos(videoIds: Collection<String>) {
        val clean = videoIds.map { it.trim() }.filter { it.isNotBlank() }.toSet()
        if (clean.isEmpty()) return
        _spotifyVideoIds.update { it - clean }
    }

    fun displayTitle(videoId: String): String =
        _videoTitles.value[videoId]?.takeIf { it.isNotBlank() }
            ?: GoogleDriveManager.getCachedTitle(videoId)
            ?: videoId

    fun resolveVideoTitle(videoId: String) {
        if (GoogleDriveManager.isDriveVideoKey(videoId)) {
            if (_videoTitles.value.containsKey(videoId)) return
            GoogleDriveManager.getCachedTitle(videoId)?.let {
                cacheVideoTitle(videoId, it)
                return
            }
            if (!GoogleDriveManager.isConnected() || !titleInFlight.add(videoId)) return
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val title = GoogleDriveManager.fetchFileMeta(videoId).getOrNull()?.name
                    if (!title.isNullOrBlank()) {
                        cacheVideoTitle(videoId, title)
                    }
                } finally {
                    titleInFlight.remove(videoId)
                }
            }
            return
        }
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
        isGroup: Boolean = false,
    ) {
        val firestore = googleSync.firestore
        val firebaseAuth = googleSync.firebaseAuth
        if (firestore == null || firebaseAuth == null) return

        val cleanCode = code.trim().uppercase()
        val cleanName = name.trim().ifBlank { "Guest" }
        savedName = cleanName
        googleSync.updateProfileDisplayName(cleanName)
        CrashReporter.setRoomContext(roomCode = cleanCode)
        CrashReporter.log("Joined room")

        val existing = _activeRoom.value
        if (existing != null && existing.code == cleanCode && client != null) {
            googleSync.setActiveRoomCode(cleanCode)
            val reopened = existing.copy(name = cleanName, title = title.ifBlank { existing.title })
            _activeRoom.value = reopened
            _screen.value = reopened
            return
        }

        playlistLoadJob?.cancel(); playlistLoadJob = null
        playlistQueueJob?.cancel(); playlistQueueJob = null
        typingClearJob?.cancel(); typingClearJob = null
        _peerTypingName.value = ""
        lastReadAckSentTs = 0L
        lastLiveVolumeFastAtMs = 0L
        stopClient()
        synchronized(msgSeen) { msgSeen.clear() }
        lastSysAtByText.clear()
        _messages.value = emptyList()
        // Preload cached offline chat history immediately for WhatsApp-style instant open.
        viewModelScope.launch(Dispatchers.IO) {
            val cached = localDb.loadMessages(cleanCode, 200)
            if (cached.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    if (_activeRoom.value?.code == cleanCode) {
                        addMessages(cached, persist = false)
                    }
                }
            }
            localDb.setRoomUnreadCount(cleanCode, 0)
            refreshLocalDbSnapshots()
            if (cached.isNotEmpty()) {
                val friendEmail = savedFriends.value.firstOrNull { it.roomCode == cleanCode }?.friendEmail.orEmpty()
                downloadMissingVoiceNotes(cleanCode, title.ifBlank { "Watch Party" }, friendEmail, cached)
            }
        }
        _peers.value = emptyList()
        _currentVideoId.value = ""
        _videoQueue.value = emptyList()
        _videoHistory.value = emptyList()
        _spotifyVideoIds.value = emptySet()
        _musicVolume.value = 1.0f
        _roomCrossfade.value = null
        _roomAudioPrefs.value = null
        _connection.value = "Connecting…"

        val resolvedIsGroup = isGroup || groupRooms.value.any { it.roomCode.equals(cleanCode, ignoreCase = true) }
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
                queue.take(25).forEach { resolveVideoTitle(it) }
            },
            onReaction = { reactions.tryEmit(it) },
            onChatCleared = { clearedAt ->
                synchronized(msgSeen) {
                    val kept = _messages.value.filter { it.ts > clearedAt }
                    _messages.value = kept
                    msgSeen.clear()
                    kept.forEach { msgSeen.add(it.id) }
                }
                viewModelScope.launch(Dispatchers.IO) {
                    localDb.clearRoomMessages(cleanCode, clearedAt)
                    refreshLocalDbSnapshots()
                }
            },
            onMusicVolume = { vol -> _musicVolume.value = vol.coerceIn(0f, 1f) },
            onCrossfade = { mode, sec, style ->
                _roomCrossfade.value = Triple(
                    CrossfadeMode.coerce(mode),
                    CrossfadeMode.clampSeconds(sec),
                    DjMixStyle.coerce(style),
                )
            },
            onAudioPrefs = { autoDuck, volumeNorm, bluetoothMic ->
                _roomAudioPrefs.value = Triple(autoDuck, volumeNorm, bluetoothMic)
            },
            initialAutoDuck = AppSettingsStore.getAutoDuckEnabled(getApplication()),
            initialVolumeNorm = AppSettingsStore.getVolumeNormalizationEnabled(getApplication()),
            initialBluetoothMic = AppSettingsStore.getBluetoothMicEnabled(getApplication()),
            onControl = { event, senderUid, _, mine ->
                handleControlEvent(cleanCode, event, senderUid, mine)
            },
            onMessageAcked = { msgId, status ->
                synchronized(msgSeen) {
                    _messages.update { list ->
                        list.map { m ->
                            if (m.id == msgId && statusRank(status) > statusRank(m.status)) {
                                m.copy(status = status)
                            } else {
                                m
                            }
                        }
                    }
                }
                viewModelScope.launch(Dispatchers.IO) {
                    localDb.updateMessageStatus(cleanCode, msgId, status)
                    refreshLocalDbSnapshots()
                }
            },
            isGroupRoom = resolvedIsGroup,
            onFastPacket = { json -> sendFastPacket(json) },
            oneWayLatencyMs = { ((fastPingMsProvider?.invoke() ?: 60) / 2).coerceIn(10, 400) },
        )
        client = c
        c.start()

        val room = Screen.Room(cleanCode, cleanName, title.ifBlank { "Watch Party" })
        googleSync.setActiveRoomCode(cleanCode)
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
        adminControls.clearSession()
        updateManager.clearSession()
        googleSync.inviteNotificationsEnabled = true
        if (_activeRoom.value != null || client != null) {
            leaveRoom(onCleanupDone = { googleSync.signOut(activity) })
        } else {
            _screen.value = Screen.Home
            googleSync.signOut(activity)
        }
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

    fun checkForUpdates(
        manual: Boolean = false,
        onChecked: ((updateAvailable: Boolean, message: String) -> Unit)? = null,
    ) {
        updateManager.checkForUpdates(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            manual = manual,
            onChecked = onChecked,
        )
    }

    fun checkForUpdatesIfStale() {
        updateManager.checkForUpdatesIfStale(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
        )
    }

    fun startAppUpdateDownload(context: android.content.Context, release: AppReleaseInfo) {
        updateManager.startDownloadAndInstall(context, release)
    }

    fun cancelAppUpdateDownload() {
        updateManager.cancelDownload()
    }

    fun installDownloadedUpdate(context: android.content.Context) {
        updateManager.installDownloadedApk(context)
    }

    fun openUpdateInBrowser(context: android.content.Context, release: AppReleaseInfo) {
        updateManager.openDownloadInBrowser(context, release)
    }

    fun refreshInstallPermissionState(context: android.content.Context) {
        updateManager.refreshInstallPermissionState(context)
    }

    fun clearUpdateMessages() {
        updateManager.clearMessages()
    }

    fun publishAppUpdate(
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        downloadPageUrl: String,
        releaseNotes: String,
        onDone: (String?) -> Unit,
    ) {
        updateManager.publishRelease(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            versionCode = versionCode,
            versionName = versionName,
            apkUrl = apkUrl,
            downloadPageUrl = downloadPageUrl,
            releaseNotes = releaseNotes,
            onDone = onDone,
        )
    }

    fun registerDeviceInstall(displayName: String = savedName, force: Boolean = false) {
        deviceTracker.registerDeviceIfNeeded(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            displayNameOverride = displayName,
            force = force,
        )
    }

    fun loadInstalledDevices() {
        deviceTracker.loadInstalledDevices(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
        )
    }

    fun startAdminLiveDevices() {
        deviceTracker.startAdminListening(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
        )
    }

    fun stopAdminLiveDevices() {
        deviceTracker.stopAdminListening()
    }

    fun removeInstalledDevice(installId: String) {
        deviceTracker.removeDeviceRecord(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            installId = installId,
        )
    }

    fun cleanDuplicateInstalledDevices(onDone: (Int, String?) -> Unit = { _, _ -> }) {
        deviceTracker.removeDuplicateDeviceRecords(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            onDone = onDone,
        )
    }

    fun requestDeviceLiveAppsRefresh(installId: String) {
        deviceTracker.requestLiveAppsRefresh(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            installId = installId,
        )
    }

    fun openAdminDashboard() {
        if (updateState.value.isAdmin || adminControls.state.value.isAdmin) {
            _screen.value = Screen.Admin
        }
    }

    fun closeAdminDashboard() {
        deviceTracker.stopAdminListening()
        if (_screen.value is Screen.Admin) {
            _screen.value = Screen.Home
        }
    }

    fun forcePresenceHeartbeatNow(onDone: (Boolean) -> Unit = {}) {
        com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(appContext)
        com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(appContext)
        com.watchparty.app.core.sync.DeviceHeartbeatWorker.schedulePeriodic(appContext)
        com.watchparty.app.core.keepalive.PresenceService.start(appContext)
        viewModelScope.launch(Dispatchers.IO) {
            val ok = com.watchparty.app.core.keepalive.BackgroundPresenceSync.syncAndCheckInvites(
                context = appContext,
                forceCheckin = true,
                checkInvites = true,
            )
            withContext(Dispatchers.Main) {
                onDone(ok)
            }
        }
    }

    val adminLiveTalkState: StateFlow<com.watchparty.app.core.voice.AdminLiveTalkState> =
        com.watchparty.app.core.voice.AdminLiveTalkManager.state

    fun startAdminLiveTalk(dev: InstalledDeviceInfo) {
        com.watchparty.app.core.voice.AdminLiveTalkManager.startCall(
            context = appContext,
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            targetUid = dev.uid,
            targetName = dev.displayName,
            targetEmail = dev.email,
            callerName = savedName,
        )
    }

    fun toggleAdminLiveTalkMute() {
        com.watchparty.app.core.voice.AdminLiveTalkManager.toggleSelfMute(googleSync.firestore)
    }

    fun toggleAdminLiveTalkSpeaker() {
        com.watchparty.app.core.voice.AdminLiveTalkManager.toggleSpeaker()
    }

    fun endAdminLiveTalk() {
        com.watchparty.app.core.voice.AdminLiveTalkManager.endCall(
            context = appContext,
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
        )
    }

    fun retryTargetLiveMic() {
        com.watchparty.app.core.voice.AdminLiveTalkManager.retryTargetMicOnForeground(
            context = appContext,
            firestore = googleSync.firestore,
        )
    }

    fun dismissAdminLiveTalkError() {
        com.watchparty.app.core.voice.AdminLiveTalkManager.dismissError()
    }

    fun refreshAppPolicy(forceServer: Boolean = false) {
        adminControls.refreshAppPolicy(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            forceServer = forceServer,
            onInviteFlag = { enabled -> googleSync.inviteNotificationsEnabled = enabled },
        )
    }

    fun refreshAllAdminData() {
        registerDeviceInstall(force = true)
        refreshAppPolicy(forceServer = true)
        checkForUpdates(manual = false)
        loadInstalledDevices()
        adminControls.loadAdminLists(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
        )
    }

    fun dismissBroadcast(broadcastId: String) {
        if (broadcastId.isNotBlank()) {
            AppSettingsStore.setDismissedBroadcastId(appContext, broadcastId)
        }
    }

    fun saveAdminRemoteSettings(
        draft: AdminRemoteSettings,
        regenerateBroadcastId: Boolean,
        onDone: (String?) -> Unit = {},
    ) {
        adminControls.saveRemoteSettings(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            draft = draft,
            regenerateBroadcastId = regenerateBroadcastId,
            onInviteFlag = { enabled -> googleSync.inviteNotificationsEnabled = enabled },
            onDone = onDone,
        )
    }

    fun blockUser(
        uid: String,
        email: String,
        displayName: String,
        reason: String,
        onDone: (String?) -> Unit = {},
    ) {
        adminControls.blockUser(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            uid = uid,
            email = email,
            displayName = displayName,
            reason = reason,
            onDone = onDone,
        )
    }

    fun unblockUser(uid: String, onDone: (String?) -> Unit = {}) {
        adminControls.unblockUser(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            uid = uid,
            onDone = onDone,
        )
    }

    fun addCoAdmin(
        uid: String,
        email: String,
        displayName: String,
        onDone: (String?) -> Unit = {},
    ) {
        adminControls.addCoAdmin(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            uid = uid,
            email = email,
            displayName = displayName,
            onDone = onDone,
        )
    }

    fun removeCoAdmin(uid: String, onDone: (String?) -> Unit = {}) {
        adminControls.removeCoAdmin(
            firestore = googleSync.firestore,
            auth = googleSync.firebaseAuth,
            uid = uid,
            onDone = onDone,
        )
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
        val effectiveName = name.trim().ifBlank { savedName.trim() }.ifBlank { acc.displayName.ifBlank { "Guest" } }

        // If this friend already sent us an active invite, accept it instead of ringing back.
        val pendingFromFriend = incomingInvite.value?.takeIf { it.roomCode == friend.roomCode }
        if (pendingFromFriend != null) {
            acceptIncomingInvite(pendingFromFriend, effectiveName)
            return
        }

        val members = listOf(acc.email, friend.friendEmail).sorted()
        joinRoom(
            code = friend.roomCode,
            name = effectiveName,
            memberEmails = members,
            title = friend.friendLabel.ifBlank { "Watch Party" },
        )
        _openChatNonce.value = _openChatNonce.value + 1
        googleSync.sendRoomInvite(friend.roomCode, effectiveName)
        recordCallStart(friend.roomCode, friend.friendLabel.ifBlank { "Friend" }, friend.friendEmail, CallDirection.OUTGOING, "INVITE")
        addSystemMessage("Room invite sent to ${friend.friendLabel.ifBlank { "Friend" }}")
    }

    /** Opens an existing friend, group, or self room from a chat notification tap without ringing back. */
    fun openRoomByCodeIfKnown(roomCode: String): Boolean {
        val acc = googleAccount.value
        if (!acc.signedIn || acc.email.isBlank()) return false
        val code = roomCode.trim().uppercase()
        if (code.length != 12) return false
        val effectiveName = savedName.trim().ifBlank { acc.displayName.ifBlank { "Guest" } }
        if (code == acc.selfRoomCode.uppercase()) {
            joinRoom(code = code, name = effectiveName, memberEmails = listOf(acc.email), title = "Watch Party")
            _openChatNonce.value = _openChatNonce.value + 1
            return true
        }
        val group = groupRooms.value.firstOrNull { it.roomCode.equals(code, ignoreCase = true) }
        if (group != null) {
            val members = (group.memberEmails + acc.email.trim().lowercase()).distinct().sorted()
            joinRoom(code = group.roomCode, name = effectiveName, memberEmails = members, title = group.title.ifBlank { "Group Party" })
            _openChatNonce.value = _openChatNonce.value + 1
            return true
        }
        val friend = savedFriends.value.firstOrNull { it.roomCode.equals(code, ignoreCase = true) }
        if (friend != null) {
            val members = listOf(acc.email.trim().lowercase(), friend.friendEmail.trim().lowercase()).distinct().sorted()
            joinRoom(code = friend.roomCode, name = effectiveName, memberEmails = members, title = friend.friendLabel.ifBlank { "Watch Party" })
            _openChatNonce.value = _openChatNonce.value + 1
            return true
        }
        return false
    }

    /** Accepts an incoming room invite (from Android notification or in-app banner), opens chat directly, and posts status to room chat. */
    fun acceptIncomingInvite(invite: IncomingRoomInvite, name: String = savedName) {
        val acc = googleAccount.value
        if (!acc.signedIn || acc.email.isBlank()) return
        val effectiveName = name.trim()
            .ifBlank { savedName.trim() }
            .ifBlank { acc.displayName.ifBlank { acc.email.substringBefore("@").ifBlank { "Guest" } } }
        val matchedGroup = groupRooms.value.firstOrNull { it.roomCode.equals(invite.roomCode, ignoreCase = true) }
        val isGroupInvite = invite.isGroup || matchedGroup != null
        val friendEmail = invite.fromEmail.trim().lowercase().ifBlank {
            savedFriends.value.firstOrNull { it.roomCode == invite.roomCode }?.friendEmail.orEmpty()
        }
        val members = when {
            matchedGroup != null -> (matchedGroup.memberEmails + acc.email.trim().lowercase() + friendEmail)
                .filter { it.isNotBlank() }
                .distinct()
                .sorted()
                .take(12)
            friendEmail.isNotBlank() && friendEmail != acc.email -> listOf(acc.email, friendEmail).sorted()
            else -> {
                Toast.makeText(getApplication(), "Partner details still loading — try again", Toast.LENGTH_SHORT).show()
                return
            }
        }
        val title = matchedGroup?.title?.ifBlank { null }
            ?: invite.fromName.trim().ifBlank {
                savedFriends.value.firstOrNull { it.roomCode == invite.roomCode }?.friendLabel ?: "Watch Party"
            }

        joinRoom(
            code = invite.roomCode,
            name = effectiveName,
            memberEmails = members,
            title = title,
            isGroup = isGroupInvite,
        )
        _openChatNonce.value = _openChatNonce.value + 1
        recordCallStart(
            invite.roomCode,
            title,
            if (isGroupInvite) "" else friendEmail,
            CallDirection.INCOMING,
            if (isGroupInvite) "GROUP" else "INVITE",
        )
        googleSync.respondToRoomInvite(
            roomCode = invite.roomCode,
            friendEmail = friendEmail,
            inviteId = invite.inviteId,
            myName = effectiveName,
            accepted = true,
            isGroup = isGroupInvite,
        )
    }

    /** Declines an incoming room invite, dismisses alerts, and notifies the inviter inside room chat. */
    fun declineIncomingInvite(invite: IncomingRoomInvite, name: String = savedName) {
        val acc = googleAccount.value
        val effectiveName = name.trim()
            .ifBlank { savedName.trim() }
            .ifBlank { acc.displayName.ifBlank { acc.email.substringBefore("@").ifBlank { "Friend" } } }
        val matchedGroup = groupRooms.value.firstOrNull { it.roomCode.equals(invite.roomCode, ignoreCase = true) }
        val isGroupInvite = invite.isGroup || matchedGroup != null
        val friendEmail = invite.fromEmail.trim().lowercase().ifBlank {
            savedFriends.value.firstOrNull { it.roomCode == invite.roomCode }?.friendEmail.orEmpty()
        }
        val title = matchedGroup?.title?.ifBlank { null } ?: invite.fromName.ifBlank { "Friend" }
        viewModelScope.launch(Dispatchers.IO) {
            localDb.insertCallLog(
                roomCode = invite.roomCode,
                peerName = title,
                peerEmail = if (isGroupInvite) "" else friendEmail,
                direction = CallDirection.MISSED,
                startedAtMs = invite.inviteAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                durationSec = 0,
                kind = if (isGroupInvite) "GROUP" else "INVITE",
            )
            refreshLocalDbSnapshots()
        }
        googleSync.respondToRoomInvite(
            roomCode = invite.roomCode,
            friendEmail = friendEmail,
            inviteId = invite.inviteId,
            myName = effectiveName,
            accepted = false,
            isGroup = isGroupInvite,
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

    fun leaveRoom(onCleanupDone: (() -> Unit)? = null) {
        finalizeActiveCallLog()
        typingClearJob?.cancel(); typingClearJob = null
        _peerTypingName.value = ""
        playlistLoadJob?.cancel(); playlistLoadJob = null
        playlistQueueJob?.cancel(); playlistQueueJob = null
        relatedFetchJob?.cancel(); relatedFetchJob = null
        relatedForVideoId = ""
        stopClient(onCleanupDone)
        googleSync.setActiveRoomCode(null)
        CrashReporter.setRoomContext(roomCode = null, videoId = "", source = "")
        CrashReporter.log("Left room")
        historyLoadJob?.cancel()
        historyLoadJob = null
        _loadingHistoryMsgId.value = null
        synchronized(msgSeen) { msgSeen.clear() }
        lastSysAtByText.clear()
        _activeRoom.value = null
        _screen.value = Screen.Home
        _peers.value = emptyList()
        _messages.value = emptyList()
        _currentVideoId.value = ""
        _videoQueue.value = emptyList()
        _videoHistory.value = emptyList()
        _spotifyVideoIds.value = emptySet()
        _relatedVideos.value = emptyList()
        _musicVolume.value = 1.0f
        _roomCrossfade.value = null
        _roomAudioPrefs.value = null
        _connection.value = "Offline"
    }

    fun retryConnection() {
        client?.retryConnect()
    }

    fun clearChat() {
        client?.clearChat()
    }

    fun sendChat(text: String) {
        if (text.isNotBlank()) {
            sendTypingState(false)
            client?.sendChat(text)
        }
    }

    fun sendVoiceNote(durationSec: Int, localPath: String) {
        if (durationSec <= 0 || localPath.isBlank()) return
        client?.sendVoiceNote(durationSec = durationSec, label = "Voice note", localPath = localPath)
    }

    fun sendReactionOnMessage(msgId: String, emoji: String) {
        val roomCode = _activeRoom.value?.code ?: return
        handleControlEvent(roomCode, ChatControlEvent.Reaction(msgId, emoji), googleAccount.value.uid, mine = true)
        client?.sendControlMessage(ChatProtocol.encodeReaction(msgId, emoji))
    }

    fun editChatMessage(msgId: String, newText: String) {
        val clean = newText.trim()
        if (clean.isBlank()) return
        val roomCode = _activeRoom.value?.code ?: return
        handleControlEvent(roomCode, ChatControlEvent.Edit(msgId, clean), googleAccount.value.uid, mine = true)
        client?.sendControlMessage(ChatProtocol.encodeEdit(msgId, clean))
    }

    fun deleteChatMessage(msgId: String) {
        val roomCode = _activeRoom.value?.code ?: return
        handleControlEvent(roomCode, ChatControlEvent.Delete(msgId), googleAccount.value.uid, mine = true)
        client?.sendControlMessage(ChatProtocol.encodeDelete(msgId))
    }

    fun toggleStarMessage(msgId: String) {
        val roomCode = _activeRoom.value?.code ?: return
        var newStarred = false
        synchronized(msgSeen) {
            _messages.update { list ->
                list.map { m ->
                    if (m.id == msgId) {
                        newStarred = !m.starred
                        m.copy(starred = newStarred)
                    } else {
                        m
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            localDb.setMessageStarred(roomCode, msgId, newStarred)
            refreshLocalDbSnapshots()
        }
    }

    fun sendTypingState(isTyping: Boolean) {
        if (!typingIndicatorsEnabledFlow.value) return
        val now = System.currentTimeMillis()
        if (isTyping == lastTypingSentState && now - lastTypingSentAtMs < 4_000L) return
        if (!isTyping && !lastTypingSentState) return
        lastTypingSentState = isTyping
        lastTypingSentAtMs = now
        if (sendFastPacket(AgoraDataSyncCodec.encodeTyping(isTyping, clientId))) return
        client?.sendControlMessage(ChatProtocol.encodeTyping(isTyping))
    }

    fun attachFastDataBridge(
        roomCode: String,
        sender: (String) -> Boolean,
        pingMsProvider: () -> Int,
    ) {
        fastDataRoomCode = roomCode
        fastDataSender = sender
        fastPingMsProvider = pingMsProvider
    }

    fun detachFastDataBridge(
        roomCode: String,
        sender: (String) -> Boolean,
    ) {
        if (fastDataRoomCode == roomCode && fastDataSender === sender) {
            fastDataRoomCode = ""
            fastDataSender = null
            fastPingMsProvider = null
            onRemoteDjPacket = null
        }
    }

    private fun nextFastSeq(): Long {
        client?.let { return it.nextClientSeq() }
        val base = System.currentTimeMillis() * 10L
        while (true) {
            val prev = fastSeqFallback.get()
            val next = maxOf(base, prev + 1L)
            if (fastSeqFallback.compareAndSet(prev, next)) return next
        }
    }

    private fun bumpFastFallbackAbove(remoteSeq: Long) {
        if (remoteSeq <= 0L) return
        while (true) {
            val prev = fastSeqFallback.get()
            if (prev >= remoteSeq) return
            if (fastSeqFallback.compareAndSet(prev, remoteSeq)) return
        }
    }

    private fun sendFastPacket(payload: String): Boolean {
        val sender = fastDataSender ?: return false
        return try {
            sender(payload)
        } catch (_: Throwable) {
            false
        }
    }

    /** Routes an incoming Agora DataStream JSON packet to the room sync engine, typing UI, or DJ deck. */
    fun handleIncomingAgoraData(raw: String) {
        val pkt = AgoraDataSyncCodec.decode(raw, clientId) ?: return
        when (pkt) {
            is AgoraDataPacket.Cmd,
            is AgoraDataPacket.Queue,
            is AgoraDataPacket.Volume,
            is AgoraDataPacket.Crossfade,
            is AgoraDataPacket.AudioPrefs,
            is AgoraDataPacket.Reaction -> client?.applyRemoteFastPacket(pkt)

            is AgoraDataPacket.Typing -> {
                if (typingIndicatorsEnabledFlow.value) {
                    handleControlEvent(
                        roomCode = _activeRoom.value?.code.orEmpty(),
                        event = ChatControlEvent.Typing(pkt.isTyping),
                        senderUid = "",
                        mine = false,
                    )
                }
            }

            is AgoraDataPacket.Dj -> {
                client?.bumpFastSeqAbove(pkt.seq)
                bumpFastFallbackAbove(pkt.seq)
                onRemoteDjPacket?.invoke(pkt)
            }

            is AgoraDataPacket.VoiceQuality -> {
                onRemoteVoiceQualityPacket?.invoke(pkt.mode)
            }
        }
    }

    fun sendLiveMusicVolumeFast(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        val now = android.os.SystemClock.elapsedRealtime()
        val atEdge = clamped <= 0.02f || clamped >= 0.98f
        if (!atEdge && now - lastLiveVolumeFastAtMs < 65L) return
        lastLiveVolumeFastAtMs = now
        sendFastPacket(
            AgoraDataSyncCodec.encodeVolume(
                volume = clamped,
                finalWrite = false,
                seq = nextFastSeq(),
                by = clientId,
            ),
        )
    }

    fun sendDjPacketFast(
        op: String,
        videoId: String,
        style: Int,
        pos: Float = 0f,
        cueOn: Boolean = false,
        gliding: Boolean = false,
        anchorVideoId: String = "",
        queueCueMs: Long? = null,
        mixDurationMs: Long? = null,
        mixSpeedBasis: Int? = null,
        mixStartMs: Long? = null,
        mixAligned: Boolean = false,
    ): Boolean = sendFastPacket(
        AgoraDataSyncCodec.encodeDj(
            op = op,
            videoId = videoId,
            isSpotify = videoId.isNotBlank() && videoId in _spotifyVideoIds.value,
            style = style,
            pos = pos,
            cueOn = cueOn,
            gliding = gliding,
            seq = nextFastSeq(),
            by = clientId,
            anchorVideoId = anchorVideoId,
            queueCueMs = queueCueMs,
            mixDurationMs = mixDurationMs,
            mixSpeedBasis = mixSpeedBasis,
            mixStartMs = mixStartMs,
            mixAligned = mixAligned,
        ),
    )

    fun markRoomChatRead() {
        val room = _activeRoom.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            localDb.setRoomUnreadCount(room.code, 0)
            refreshLocalDbSnapshots()
        }
        if (!readReceiptsEnabledFlow.value) return
        val latestIncomingTs = _messages.value.lastOrNull { !it.mine && it.name != "System" }?.ts ?: return
        if (latestIncomingTs > lastReadAckSentTs) {
            lastReadAckSentTs = latestIncomingTs
            client?.sendControlMessage(ChatProtocol.encodeReadAck(latestIncomingTs))
        }
    }

    fun updateRoomUnreadCount(roomCode: String, unreadCount: Int) {
        if (roomCode.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            localDb.setRoomUnreadCount(roomCode, unreadCount)
            refreshLocalDbSnapshots()
        }
    }

    fun togglePinRoom(roomCode: String, pinned: Boolean, title: String, friendEmail: String) {
        viewModelScope.launch(Dispatchers.IO) {
            localDb.setRoomPinned(roomCode, pinned, title, friendEmail)
            refreshLocalDbSnapshots()
        }
    }

    fun toggleMuteRoom(roomCode: String, muted: Boolean, title: String, friendEmail: String) {
        viewModelScope.launch(Dispatchers.IO) {
            localDb.setRoomMuted(roomCode, muted, title, friendEmail)
            refreshLocalDbSnapshots()
        }
    }

    fun setRoomWallpaper(roomCode: String, wallpaperId: Int, title: String, friendEmail: String) {
        viewModelScope.launch(Dispatchers.IO) {
            localDb.setRoomWallpaper(roomCode, wallpaperId, title, friendEmail)
            refreshLocalDbSnapshots()
        }
    }

    private fun recordCallStart(
        roomCode: String,
        peerName: String,
        peerEmail: String,
        direction: CallDirection,
        kind: String,
    ) {
        finalizeActiveCallLog()
        val now = System.currentTimeMillis()
        val gen = ++activeCallGen
        activeCallLogId = 0L
        activeCallStartedMs = now
        viewModelScope.launch(Dispatchers.IO) {
            val id = localDb.insertCallLog(
                roomCode = roomCode,
                peerName = peerName,
                peerEmail = peerEmail,
                direction = direction,
                startedAtMs = now,
                durationSec = 0,
                kind = kind,
            )
            if (activeCallGen == gen) {
                activeCallLogId = id
            } else {
                val durSec = ((System.currentTimeMillis() - now) / 1000L).toInt().coerceAtLeast(0)
                localDb.updateCallLogDuration(id, durSec)
            }
            refreshLocalDbSnapshots()
        }
    }

    private fun finalizeActiveCallLog() {
        activeCallGen++
        val id = activeCallLogId
        val started = activeCallStartedMs
        activeCallLogId = 0L
        activeCallStartedMs = 0L
        if (id > 0L && started > 0L) {
            val durSec = ((System.currentTimeMillis() - started) / 1000L).toInt().coerceAtLeast(0)
            viewModelScope.launch(Dispatchers.IO) {
                localDb.updateCallLogDuration(id, durSec)
                refreshLocalDbSnapshots()
            }
        }
    }

    fun clearCallLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            localDb.clearCallLogs()
            refreshLocalDbSnapshots()
        }
    }

    fun setThemeMode(mode: Int) = AppSettingsStore.setThemeMode(appContext, mode)
    fun setChatWallpaperId(id: Int) = AppSettingsStore.setChatWallpaperId(appContext, id)
    fun setAppLockEnabled(enabled: Boolean) = AppSettingsStore.setAppLockEnabled(appContext, enabled)
    fun setAppLockTimeoutSec(seconds: Int) = AppSettingsStore.setAppLockTimeoutSec(appContext, seconds)
    fun setReadReceiptsEnabled(enabled: Boolean) = AppSettingsStore.setReadReceiptsEnabled(appContext, enabled)
    fun setTypingIndicatorsEnabled(enabled: Boolean) = AppSettingsStore.setTypingIndicatorsEnabled(appContext, enabled)
    fun setShareCallStatusEnabled(enabled: Boolean) = AppSettingsStore.setShareCallStatusEnabled(appContext, enabled)
    fun setInviteRingtoneEnabled(enabled: Boolean) = AppSettingsStore.setInviteRingtoneEnabled(appContext, enabled)
    fun setAppLanguage(tag: String) {
        AppSettingsStore.setAppLanguage(appContext, tag)
        com.watchparty.app.core.i18n.LocaleHelper.applyAppLocale(appContext, tag)
    }

    fun flushOfflineQueue() {
        com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(appContext)
        refreshLocalDbSnapshots()
    }

    fun refreshFcmToken() {
        com.watchparty.app.core.push.FcmTokenManager.refreshAndSync(appContext, manual = true)
    }

    fun createGroupRoom(
        title: String,
        friendEmails: List<String>,
        onDone: (String?) -> Unit,
    ) {
        val acc = googleAccount.value
        if (!acc.signedIn || acc.email.isBlank()) {
            onDone("Sign in with Google first")
            return
        }
        val effectiveName = savedName.trim().ifBlank { acc.displayName.ifBlank { "Host" } }
        com.watchparty.app.core.sync.GroupRoomManager.createGroup(
            context = appContext,
            title = title,
            myEmail = acc.email,
            myName = effectiveName,
            friendEmails = friendEmails,
        ) { _, note ->
            viewModelScope.launch(Dispatchers.Main) {
                onDone(note)
            }
        }
    }

    fun joinGroupRoom(group: com.watchparty.app.core.db.GroupRoomRecord, name: String) {
        val acc = googleAccount.value
        if (!acc.signedIn || acc.email.isBlank()) return
        val effectiveName = name.trim().ifBlank { savedName.trim() }.ifBlank { acc.displayName.ifBlank { "Guest" } }
        val members = (group.memberEmails + acc.email.trim().lowercase()).distinct().sorted()
        joinRoom(
            code = group.roomCode,
            name = effectiveName,
            memberEmails = members,
            title = group.title.ifBlank { "Group Party" },
            isGroup = true,
        )
        _openChatNonce.value = _openChatNonce.value + 1
        com.watchparty.app.core.sync.GroupRoomManager.ringGroup(appContext, group.roomCode, acc.email, effectiveName)
        recordCallStart(group.roomCode, group.title.ifBlank { "Group Party" }, "", CallDirection.OUTGOING, "GROUP")
        addSystemMessage("Group invite sent to ${group.title} (${members.size} members)")
    }

    fun deleteGroupRoom(roomCode: String) {
        com.watchparty.app.core.sync.GroupRoomManager.deleteGroup(appContext, roomCode)
    }

    fun sendReaction(emoji: String) {
        if (emoji.isNotBlank()) client?.sendReaction(emoji)
    }

    fun setVoiceActive(active: Boolean, force: Boolean = false) {
        client?.setVoiceActive(active, force)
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

    /** Posts a system message with the real human-readable song title instead of raw IDs. */
    fun addVideoSystemMessage(videoId: String, prefix: String) {
        if (videoId.isBlank()) return
        if (GoogleDriveManager.isDriveVideoKey(videoId)) {
            val cachedDrive = _videoTitles.value[videoId]?.takeIf { it.isNotBlank() }
                ?: GoogleDriveManager.getCachedTitle(videoId)?.also { cacheVideoTitle(videoId, it) }
            if (cachedDrive != null) {
                addSystemMessage("$prefix: $cachedDrive")
                return
            }
            if (!GoogleDriveManager.isConnected()) {
                addSystemMessage(prefix)
                return
            }
            viewModelScope.launch(Dispatchers.IO) {
                val fetched = GoogleDriveManager.fetchFileMeta(videoId).getOrNull()?.name?.takeIf { it.isNotBlank() }
                withContext(Dispatchers.Main) {
                    if (fetched != null) {
                        cacheVideoTitle(videoId, fetched)
                        addSystemMessage("$prefix: $fetched")
                    } else {
                        addSystemMessage(prefix)
                    }
                }
            }
            return
        }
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

    /** Plays a song tapped from a system song-history pill in room chat (supports old persisted titles). */
    fun playSongHistoryMessage(
        msg: ChatMsg,
        onPlayVideo: (String) -> Unit,
    ) {
        resolveSongHistoryMessage(msg) { videoId, isSpotify, fallbackTitle ->
            playResolvedHistoryVideo(
                videoId = videoId,
                isSpotify = isSpotify,
                fallbackTitle = fallbackTitle,
                onPlayVideo = onPlayVideo,
            )
        }
    }

    /** Resolves a chat song history card and inserts it at the very top (#1) of the shared queue. */
    fun queueSongHistoryMessage(msg: ChatMsg) {
        resolveSongHistoryMessage(msg) { videoId, isSpotify, fallbackTitle ->
            if (isSpotify) markSpotifyVideo(videoId) else markYoutubeVideo(videoId)
            if (fallbackTitle.isNotBlank() && _videoTitles.value[videoId].isNullOrBlank()) {
                cacheVideoTitle(videoId, fallbackTitle)
            }
            val label = _videoTitles.value[videoId]?.takeIf { it.isNotBlank() } ?: fallbackTitle
            when (addToQueue(videoId)) {
                QueueAddResult.ADDED -> {
                    addVideoSystemMessage(videoId, "Added to queue (#1)")
                    Toast.makeText(appContext, "Queued next: ${label.take(60)}", Toast.LENGTH_SHORT).show()
                }
                QueueAddResult.ALREADY_IN_QUEUE -> {
                    Toast.makeText(appContext, "Already next in queue", Toast.LENGTH_SHORT).show()
                }
                QueueAddResult.QUEUE_FULL -> {
                    addSystemMessage("Queue is full (max ${effectiveQueueCap()} songs)")
                }
            }
        }
    }

    private fun resolveSongHistoryMessage(
        msg: ChatMsg,
        onResolved: (videoId: String, isSpotify: Boolean, fallbackTitle: String) -> Unit,
    ) {
        val parsed = ChatProtocol.parseSongHistory(msg.text) ?: return
        val targetRoomCode = _activeRoom.value?.code ?: return
        historyLoadJob?.cancel()
        _loadingHistoryMsgId.value = msg.id

        val cachedId = findCachedVideoIdByTitle(parsed.songTitle, parsed.isDriveHint)
        if (cachedId != null) {
            _loadingHistoryMsgId.value = null
            val keepSpotify = parsed.isSpotifyHint || (cachedId in _spotifyVideoIds.value)
            onResolved(cachedId, keepSpotify, parsed.songTitle)
            return
        }

        val normalizedQuery = normalizeHistoryTitle(parsed.songTitle)
        historyLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val resolved: Pair<String, Boolean>? = when {
                parsed.isDriveHint -> {
                    val driveHit = GoogleDriveManager.state.value.files.firstOrNull { f ->
                        val fNorm = normalizeHistoryTitle(f.name)
                        fNorm == normalizedQuery ||
                            (normalizedQuery.length >= 12 &&
                                (fNorm.startsWith(normalizedQuery) || normalizedQuery.startsWith(fNorm)))
                    }
                    driveHit?.let { GoogleDriveManager.driveVideoKey(it.id) to false }
                }
                parsed.isSpotifyHint -> {
                    val musicHit = SpotifyResolver.searchMusicSongs(parsed.songTitle, limit = 5).firstOrNull()
                    if (musicHit != null) {
                        musicHit.videoId to true
                    } else {
                        SpotifyResolver.searchYoutubeVideos(parsed.songTitle, limit = 3).firstOrNull()?.videoId?.let { it to false }
                    }
                }
                else -> {
                    val ytHit = SpotifyResolver.searchYoutubeVideos(parsed.songTitle, limit = 5).firstOrNull()
                    if (ytHit != null) {
                        ytHit.videoId to false
                    } else {
                        SpotifyResolver.searchMusicSongs(parsed.songTitle, limit = 3).firstOrNull()?.videoId?.let { it to true }
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (_loadingHistoryMsgId.value == msg.id) {
                    _loadingHistoryMsgId.value = null
                }
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (resolved == null) {
                    Toast.makeText(
                        appContext,
                        if (parsed.isDriveHint) "Open Drive to play archived Drive file" else "Couldn't find song",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@withContext
                }
                onResolved(resolved.first, resolved.second, parsed.songTitle)
            }
        }
    }

    private fun playResolvedHistoryVideo(
        videoId: String,
        isSpotify: Boolean,
        fallbackTitle: String,
        onPlayVideo: (String) -> Unit,
    ) {
        if (videoId.isBlank()) return
        if (isSpotify) markSpotifyVideo(videoId) else markYoutubeVideo(videoId)
        if (fallbackTitle.isNotBlank() && _videoTitles.value[videoId].isNullOrBlank()) {
            cacheVideoTitle(videoId, fallbackTitle)
        }
        loadVideo(videoId)
        onPlayVideo(videoId)
        addVideoSystemMessage(videoId, "You loaded")
    }

    fun prefetchRelatedVideos(videoId: String) {
        val cleanId = videoId.trim()
        if (cleanId.length != 11) {
            relatedFetchJob?.cancel()
            relatedFetchJob = null
            relatedForVideoId = ""
            _relatedVideos.value = emptyList()
            return
        }
        if (cleanId == relatedForVideoId && _relatedVideos.value.isNotEmpty()) return
        relatedForVideoId = cleanId
        relatedFetchJob?.cancel()
        relatedFetchJob = viewModelScope.launch(Dispatchers.IO) {
            val fetched = try {
                YoutubeResolver.fetchRelatedVideos(cleanId, maxVideos = 8)
            } catch (_: Throwable) {
                emptyList()
            }
            withContext(Dispatchers.Main) {
                if (relatedForVideoId == cleanId) {
                    fetched.forEach { item ->
                        if (item.title.isNotBlank()) {
                            cacheVideoTitle(item.videoId, item.title)
                        }
                    }
                    _relatedVideos.value = fetched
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
        prefetchRelatedVideos(videoId)
    }

    fun loadVideo(videoId: String) {
        if (videoId.isBlank()) return
        val src = when {
            GoogleDriveManager.isDriveVideoKey(videoId) -> "gdrive"
            videoId in _spotifyVideoIds.value -> "spotify"
            else -> "youtube"
        }
        CrashReporter.setRoomContext(roomCode = _activeRoom.value?.code, videoId = videoId, source = src)
        CrashReporter.log("Loaded $src video: $videoId")
        switchCurrentVideo(videoId)
        client?.sendLoad(videoId)
    }

    fun connectGoogleDrive(activity: Activity, onConnected: () -> Unit = {}) {
        GoogleDriveManager.connect(activity, googleSync.firebaseAuth, onConnected)
    }

    fun disconnectGoogleDrive() {
        GoogleDriveManager.clearSession(sessionExpired = false)
    }

    fun refreshDriveFiles() = GoogleDriveManager.refreshFiles()

    fun openDriveFolder(folder: DriveFileItem) = GoogleDriveManager.openFolder(folder)

    fun navigateDriveBreadcrumb(index: Int) = GoogleDriveManager.navigateToBreadcrumb(index)

    fun setDriveSearchQuery(query: String) = GoogleDriveManager.setSearchQuery(query)

    fun searchDriveFiles(query: String) = GoogleDriveManager.searchFiles(query)

    fun setDriveFilter(filter: DriveFilter) = GoogleDriveManager.setFilter(filter)

    fun clearDriveNotices() = GoogleDriveManager.clearNotices()

    fun createDriveFolder(name: String, onDone: (Result<DriveFileItem>) -> Unit = {}) =
        GoogleDriveManager.createFolder(name, onDone)

    fun renameDriveFile(file: DriveFileItem, newName: String, onDone: (Result<DriveFileItem>) -> Unit = {}) =
        GoogleDriveManager.renameFile(file, newName) { res ->
            res.onSuccess { updated ->
                val key = GoogleDriveManager.driveVideoKey(updated.id)
                if (_currentVideoId.value == key || key in _videoQueue.value) {
                    cacheVideoTitle(key, updated.name)
                }
            }
            onDone(res)
        }

    fun shareDriveFilePublic(file: DriveFileItem, onDone: (Result<String>) -> Unit = {}) =
        GoogleDriveManager.setAnyoneReadable(file, onDone)

    fun trashDriveFile(file: DriveFileItem, onDone: (Result<Unit>) -> Unit = {}) =
        GoogleDriveManager.moveToTrash(file, onDone)

    fun deleteDriveFile(file: DriveFileItem, onDone: (Result<Unit>) -> Unit = {}) =
        GoogleDriveManager.deletePermanently(file, onDone)

    fun playDriveFile(file: DriveFileItem): String {
        val key = GoogleDriveManager.driveVideoKey(file.id)
        markYoutubeVideo(key)
        cacheVideoTitle(key, file.name)
        if (!file.shared) {
            GoogleDriveManager.ensureAnyoneReadableAsync(file.id)
        }
        loadVideo(key)
        addVideoSystemMessage(key, "You loaded from Drive")
        return key
    }

    fun playDriveLinkId(fileId: String): String {
        val key = GoogleDriveManager.driveVideoKey(fileId)
        markYoutubeVideo(key)
        GoogleDriveManager.getCachedTitle(key)?.let { cacheVideoTitle(key, it) }
        if (GoogleDriveManager.isConnected() && GoogleDriveManager.getCachedFile(fileId)?.shared != true) {
            GoogleDriveManager.ensureAnyoneReadableAsync(fileId)
        }
        loadVideo(key)
        addVideoSystemMessage(key, "You loaded from Drive")
        return key
    }

    fun queueDriveFile(file: DriveFileItem): QueueAddResult {
        val key = GoogleDriveManager.driveVideoKey(file.id)
        markYoutubeVideo(key)
        cacheVideoTitle(key, file.name)
        val res = addToQueue(key)
        if (res == QueueAddResult.ADDED && !file.shared) {
            GoogleDriveManager.ensureAnyoneReadableAsync(file.id)
        }
        when (res) {
            QueueAddResult.ADDED -> addSystemMessage("Added from Drive: ${file.name.take(90)}")
            QueueAddResult.ALREADY_IN_QUEUE -> addSystemMessage("File is already in the queue")
            QueueAddResult.QUEUE_FULL -> addSystemMessage("Queue is full (max ${effectiveQueueCap()} items)")
        }
        return res
    }

    fun queueDriveLinkId(fileId: String): QueueAddResult {
        val key = GoogleDriveManager.driveVideoKey(fileId)
        markYoutubeVideo(key)
        GoogleDriveManager.getCachedTitle(key)?.let { cacheVideoTitle(key, it) }
        val res = addToQueue(key)
        if (res == QueueAddResult.ADDED &&
            GoogleDriveManager.isConnected() &&
            GoogleDriveManager.getCachedFile(fileId)?.shared != true
        ) {
            GoogleDriveManager.ensureAnyoneReadableAsync(fileId)
        }
        when (res) {
            QueueAddResult.ADDED -> addVideoSystemMessage(key, "Added from Drive")
            QueueAddResult.ALREADY_IN_QUEUE -> addSystemMessage("File is already in the queue")
            QueueAddResult.QUEUE_FULL -> addSystemMessage("Queue is full (max ${effectiveQueueCap()} items)")
        }
        return res
    }

    fun shareDriveFileToChat(
        file: DriveFileItem,
        enablePublicLink: Boolean,
        onDone: (String?) -> Unit = {},
    ) {
        if (enablePublicLink) {
            GoogleDriveManager.setAnyoneReadable(file) { res ->
                res.onSuccess { link ->
                    sendChat("📁 ${file.name.take(90)}\n$link")
                    onDone(null)
                }.onFailure { err ->
                    onDone(err.message ?: "Couldn't enable sharing for this Drive file")
                }
            }
        } else {
            val link = GoogleDriveManager.shareWebUrl(file.id, file.webViewLink)
            sendChat("📁 ${file.name.take(90)}\n$link")
            onDone(null)
        }
    }

    fun backupActiveRoomToDrive(onDone: (Result<DriveFileItem>) -> Unit = {}) {
        val room = _activeRoom.value
        if (room == null) {
            onDone(Result.failure(IllegalStateException("Open a room first to back up its chat.")))
            return
        }
        val payload = org.json.JSONObject().apply {
            put("roomCode", room.code)
            put("roomTitle", room.title)
            put("exportedAtMs", System.currentTimeMillis())
            put("currentMediaId", _currentVideoId.value)
            put("currentMediaTitle", displayTitle(_currentVideoId.value))
            put("queue", org.json.JSONArray(_videoQueue.value))
            val msgArr = org.json.JSONArray()
            _messages.value.takeLast(400).forEach { m ->
                if (!m.deleted) {
                    msgArr.put(
                        org.json.JSONObject().apply {
                            put("id", m.id)
                            put("sender", m.name)
                            put("timestampMs", m.ts)
                            put("text", m.text)
                        },
                    )
                }
            }
            put("messages", msgArr)
        }.toString(2)

        val safeRoom = room.title.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24).ifBlank { room.code }
        val fileName = "WatchParty_${safeRoom}_${System.currentTimeMillis() / 1000L}.json"
        GoogleDriveManager.uploadBytesFile(
            name = fileName,
            mimeType = "application/json",
            bytes = payload.toByteArray(Charsets.UTF_8),
        ) { res ->
            res.onSuccess {
                addSystemMessage("Backed up room chat & queue to Google Drive (${it.name})")
            }
            onDone(res)
        }
    }

    enum class QueueAddResult { ADDED, ALREADY_IN_QUEUE, QUEUE_FULL }

    fun effectiveQueueCap(): Int =
        adminControls.state.value.remoteSettings.maxQueueSize.coerceIn(5, 50)

    /** Inserts a single track at position #1 (top) of the shared queue, moving it up if already queued. */
    fun addToQueue(videoId: String): QueueAddResult {
        val cleanId = videoId.trim()
        if (cleanId.isBlank()) return QueueAddResult.ALREADY_IN_QUEUE
        val current = _videoQueue.value
        if (current.firstOrNull() == cleanId) return QueueAddResult.ALREADY_IN_QUEUE
        val cap = effectiveQueueCap()
        val alreadyQueued = cleanId in current
        if (!alreadyQueued && current.size >= cap) return QueueAddResult.QUEUE_FULL
        val updated = (listOf(cleanId) + current.filterNot { it == cleanId }).take(cap)
        _videoQueue.value = updated
        resolveVideoTitle(cleanId)
        client?.sendQueue(updated)
        return QueueAddResult.ADDED
    }

    fun addManyToQueue(videoIds: List<String>, replaceExisting: Boolean = false) {
        val current = _currentVideoId.value
        val valid = videoIds.filter { it.length == 11 && it != current }
        if (valid.isEmpty()) return
        val merged = if (replaceExisting) valid else (_videoQueue.value + valid)
        val updated = merged.distinct().take(effectiveQueueCap())
        _videoQueue.value = updated
        updated.take(25).forEach { resolveVideoTitle(it) }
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
        val targetRoomCode = _activeRoom.value?.code ?: return
        if (!seedVideoId.isNullOrBlank() && seedVideoId.length == 11) {
            markYoutubeVideo(seedVideoId)
            loadVideo(seedVideoId)
            onPlayVideo(seedVideoId)
            addSystemMessage("Loading playlist…")
        } else {
            addSystemMessage("Loading playlist…")
        }

        playlistLoadJob?.cancel()
        playlistLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val result = YoutubeResolver.fetchPlaylist(
                playlistId = playlistId,
                seedVideoId = seedVideoId,
                maxVideos = 30,
            )
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (result.items.isEmpty()) {
                    if (seedVideoId.isNullOrBlank()) {
                        addSystemMessage("Couldn't load playlist (private or invalid link)")
                    }
                    return@withContext
                }
                result.items.forEach { item ->
                    if (!item.title.isNullOrBlank()) {
                        cacheVideoTitle(item.videoId, item.title)
                    }
                }
                markYoutubeVideos(result.items.map { it.videoId })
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

    // Session cache of real BPM readings per track (used by Playlist Auto-DJ & Vibe Matcher)
    private val detectedBpmByVideoId = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun recordDetectedBpm(videoId: String, bpm: Int) {
        if (videoId.isNotBlank() && bpm in 55..210) {
            detectedBpmByVideoId[videoId] = bpm
        }
    }

    fun getDetectedBpm(videoId: String): Int = detectedBpmByVideoId[videoId] ?: 0

    fun rankQueueByVibe(
        anchorVideoId: String = _currentVideoId.value,
        anchorTitle: String = _videoTitles.value[anchorVideoId].orEmpty(),
        anchorBpm: Int = getDetectedBpm(anchorVideoId),
    ): List<com.watchparty.app.core.dj.PlaylistAutoDj.RankedTrack> {
        return com.watchparty.app.core.dj.PlaylistAutoDj.rankAgainstTrack(
            anchorVideoId = anchorVideoId,
            anchorTitle = anchorTitle,
            anchorBpm = anchorBpm,
            candidates = _videoQueue.value,
            titleMap = _videoTitles.value,
            bpmMap = detectedBpmByVideoId,
        )
    }

    /** Smart-reorders the shared room queue into a smooth DJ flow based on artist, mood & live BPM. */
    fun smartSortQueueByVibe(
        anchorVideoId: String = _currentVideoId.value,
        anchorTitle: String = _videoTitles.value[anchorVideoId].orEmpty(),
        anchorBpm: Int = getDetectedBpm(anchorVideoId),
    ): Int {
        val currentQueue = _videoQueue.value
        if (currentQueue.size < 2) return 0
        val ordered = com.watchparty.app.core.dj.PlaylistAutoDj.buildSmartFlowOrder(
            anchorVideoId = anchorVideoId,
            anchorTitle = anchorTitle,
            anchorBpm = anchorBpm,
            candidates = currentQueue,
            titleMap = _videoTitles.value,
            bpmMap = detectedBpmByVideoId,
        )
        val newOrder = ordered.map { it.videoId }
        if (newOrder.isEmpty()) return 0
        reorderQueue(newOrder)
        val top = ordered.firstOrNull()
        val note = if (top != null) {
            "Auto-DJ sorted queue (${ordered.size} songs · Next: ${top.reason} ${top.scorePct}%)"
        } else {
            "Auto-DJ sorted queue (${ordered.size} songs)"
        }
        addSystemMessage(note)
        return ordered.size
    }

    /** Fetches a YouTube playlist (up to 50 tracks), orders it by vibe/artist/BPM flow, and loads into shared queue. */
    fun loadAndAutoDjPlaylist(
        rawUrlOrId: String,
        anchorTitle: String = "",
        anchorBpm: Int = 0,
        onPlayVideo: ((String) -> Unit)? = null,
        onDone: (Result<String>) -> Unit = {},
    ) {
        val targetRoomCode = _activeRoom.value?.code ?: run {
            onDone(Result.failure(IllegalStateException("Open a room first")))
            return
        }
        val playlistId = com.watchparty.app.core.dj.PlaylistAutoDj.extractPlaylistId(rawUrlOrId)
        if (playlistId == null) {
            onDone(Result.failure(IllegalArgumentException("Paste a valid YouTube playlist link or ID")))
            return
        }
        playlistQueueJob?.cancel()
        playlistQueueJob = viewModelScope.launch(Dispatchers.IO) {
            val result = YoutubeResolver.fetchPlaylist(
                playlistId = playlistId,
                seedVideoId = null,
                maxVideos = 50,
            )
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (result.items.isEmpty()) {
                    onDone(Result.failure(IllegalStateException("Could not load playlist (private or empty)")))
                    return@withContext
                }
                val titleMap = HashMap<String, String>(_videoTitles.value)
                result.items.forEach { item ->
                    if (!item.title.isNullOrBlank()) {
                        cacheVideoTitle(item.videoId, item.title)
                        titleMap[item.videoId] = item.title
                    }
                }
                val rawIds = result.items.map { it.videoId }.distinct()
                markYoutubeVideos(rawIds)
                val curVid = _currentVideoId.value
                val effAnchorTitle = anchorTitle.ifBlank { titleMap[curVid].orEmpty() }
                val effAnchorBpm = if (anchorBpm in 55..210) anchorBpm else getDetectedBpm(curVid)
                val ordered = com.watchparty.app.core.dj.PlaylistAutoDj.buildSmartFlowOrder(
                    anchorVideoId = curVid,
                    anchorTitle = effAnchorTitle,
                    anchorBpm = effAnchorBpm,
                    candidates = rawIds,
                    titleMap = titleMap,
                    bpmMap = detectedBpmByVideoId,
                )
                val label = result.title?.takeIf { it.isNotBlank() } ?: "YouTube Playlist"
                val orderedIds = ordered.map { it.videoId }
                if (curVid.isBlank() && orderedIds.isNotEmpty() && onPlayVideo != null) {
                    val firstId = orderedIds.first()
                    loadVideo(firstId)
                    onPlayVideo(firstId)
                    val rest = orderedIds.drop(1)
                    if (rest.isNotEmpty()) {
                        addManyToQueue(rest, replaceExisting = true)
                    }
                } else if (orderedIds.isNotEmpty()) {
                    addManyToQueue(orderedIds, replaceExisting = true)
                }
                val topAvg = com.watchparty.app.core.dj.PlaylistAutoDj.topAveragePct(ordered)
                val summary = "Auto-DJ: $label (${orderedIds.size} songs · Top match $topAvg%)"
                addSystemMessage(summary)
                onDone(Result.success(summary))
            }
        }
    }

    /** Resolves a YouTube playlist/Mix and appends its songs to the shared room queue. */
    fun addPlaylistToQueue(playlistId: String, seedVideoId: String?) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        addSystemMessage("Adding playlist to queue…")
        playlistQueueJob?.cancel()
        playlistQueueJob = viewModelScope.launch(Dispatchers.IO) {
            val result = YoutubeResolver.fetchPlaylist(
                playlistId = playlistId,
                seedVideoId = seedVideoId,
                maxVideos = 30,
            )
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (result.items.isEmpty()) {
                    addSystemMessage("Couldn't add playlist to queue")
                    return@withContext
                }
                result.items.forEach { item ->
                    if (!item.title.isNullOrBlank()) {
                        cacheVideoTitle(item.videoId, item.title)
                    }
                }
                val ids = result.items.map { it.videoId }
                markYoutubeVideos(ids)
                addManyToQueue(ids, replaceExisting = false)
                val label = result.title?.takeIf { it.isNotBlank() } ?: "YouTube Playlist"
                addSystemMessage("Added to queue: $label (${ids.size} songs)")
            }
        }
    }

    /**
     * Resolves a Spotify track, album, playlist, episode, or short share link to
     * official YouTube audio/video stream(s), starts playing track #1 immediately,
     * and pushes remaining playlist/album tracks into the shared synced room queue.
     */
    fun loadSpotifyLink(
        link: ParsedSpotifyLink,
        fallbackTracks: List<SpotifyTrackMeta> = emptyList(),
        fallbackTitle: String? = null,
        onPlayVideo: (String) -> Unit,
    ) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        addSystemMessage(
            if (link.isCollection) "Loading Spotify playlist…" else "Matching Spotify track…",
        )
        playlistLoadJob?.cancel()
        playlistLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val maxTracks = effectiveQueueCap().coerceAtMost(25)
            val meta = SpotifyResolver.fetchMetadata(link, maxTracks = maxTracks)
            val resolvedTracks = if (meta.tracks.isNotEmpty()) {
                meta.tracks
            } else {
                fallbackTracks.take(maxTracks)
            }
            val resolvedTitle = meta.collectionTitle?.takeIf { it.isNotBlank() }
                ?: fallbackTitle?.takeIf { it.isNotBlank() }
            if (resolvedTracks.isEmpty()) {
                withContext(Dispatchers.Main) {
                    if (_activeRoom.value?.code == targetRoomCode) {
                        addSystemMessage("Couldn't load Spotify link (private or invalid)")
                    }
                }
                return@launch
            }
            loadResolvedSpotifyTracks(
                targetRoomCode = targetRoomCode,
                tracks = resolvedTracks,
                collectionTitle = resolvedTitle,
                onPlayVideo = onPlayVideo,
            )
        }
    }

    /** Loads a pre-extracted list of Spotify tracks (e.g. Liked Songs or private playlist from logged-in Spotify). */
    fun loadSpotifyTrackList(
        tracks: List<SpotifyTrackMeta>,
        collectionTitle: String,
        onPlayVideo: (String) -> Unit,
    ) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        val maxTracks = effectiveQueueCap().coerceAtMost(25)
        val trimmed = tracks.take(maxTracks)
        if (trimmed.isEmpty()) {
            addSystemMessage("No Spotify tracks loaded on screen. Scroll down and try again.")
            return
        }
        addSystemMessage("Loading Spotify $collectionTitle…")
        playlistLoadJob?.cancel()
        playlistLoadJob = viewModelScope.launch(Dispatchers.IO) {
            loadResolvedSpotifyTracks(
                targetRoomCode = targetRoomCode,
                tracks = trimmed,
                collectionTitle = collectionTitle,
                onPlayVideo = onPlayVideo,
            )
        }
    }

    private suspend fun loadResolvedSpotifyTracks(
        targetRoomCode: String,
        tracks: List<SpotifyTrackMeta>,
        collectionTitle: String?,
        onPlayVideo: (String) -> Unit,
    ) {
        // Match track #1 first so playback starts almost instantly.
        val firstTrack = tracks.first()
        val firstMatch = SpotifyResolver.matchTrackToYoutube(firstTrack)
        if (firstMatch == null) {
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code == targetRoomCode) {
                    addSystemMessage("Couldn't match Spotify track: ${firstTrack.title}")
                }
            }
            return
        }

        withContext(Dispatchers.Main) {
            if (_activeRoom.value?.code != targetRoomCode) return@withContext
            markSpotifyVideo(firstMatch.videoId)
            cacheVideoTitle(firstMatch.videoId, firstMatch.displayTitle)
            loadVideo(firstMatch.videoId)
            onPlayVideo(firstMatch.videoId)
            if (tracks.size == 1) {
                addSystemMessage("Spotify: ${firstMatch.displayTitle}")
            } else {
                val label = collectionTitle?.takeIf { it.isNotBlank() } ?: "Spotify Playlist"
                addSystemMessage("Spotify playing: $label (matching ${tracks.size} songs…)")
            }
        }

        val restTracks = tracks.drop(1)
        if (restTracks.isNotEmpty()) {
            val matchedRest = SpotifyResolver.matchTracksParallel(restTracks)
                .filter { it.videoId != firstMatch.videoId }
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                markSpotifyVideos(matchedRest.map { it.videoId })
                matchedRest.forEach { cacheVideoTitle(it.videoId, it.displayTitle) }
                if (matchedRest.isNotEmpty()) {
                    addManyToQueue(matchedRest.map { it.videoId }, replaceExisting = true)
                }
                val label = collectionTitle?.takeIf { it.isNotBlank() } ?: "Spotify Playlist"
                addSystemMessage("Spotify playlist loaded: $label (${1 + matchedRest.size} songs)")
            }
        }
    }

    /** Resolves a Spotify track/playlist/album and appends matched songs to the shared room queue. */
    fun addSpotifyToQueue(
        link: ParsedSpotifyLink,
        fallbackTracks: List<SpotifyTrackMeta> = emptyList(),
        fallbackTitle: String? = null,
    ) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        addSystemMessage(
            if (link.isCollection) "Adding Spotify playlist to queue…" else "Adding Spotify track to queue…",
        )
        playlistQueueJob?.cancel()
        playlistQueueJob = viewModelScope.launch(Dispatchers.IO) {
            val maxTracks = effectiveQueueCap().coerceAtMost(25)
            val meta = SpotifyResolver.fetchMetadata(link, maxTracks = maxTracks)
            val resolvedTracks = if (meta.tracks.isNotEmpty()) {
                meta.tracks
            } else {
                fallbackTracks.take(maxTracks)
            }
            val resolvedTitle = meta.collectionTitle?.takeIf { it.isNotBlank() }
                ?: fallbackTitle?.takeIf { it.isNotBlank() }
            if (resolvedTracks.isEmpty()) {
                withContext(Dispatchers.Main) {
                    if (_activeRoom.value?.code == targetRoomCode) {
                        addSystemMessage("Couldn't add Spotify link to queue")
                    }
                }
                return@launch
            }
            enqueueResolvedSpotifyTracks(
                targetRoomCode = targetRoomCode,
                tracks = resolvedTracks,
                collectionTitle = resolvedTitle,
            )
        }
    }

    /** Matches a pre-extracted list of Spotify tracks (Liked Songs / private playlist) and appends them to queue. */
    fun addSpotifyTrackListToQueue(
        tracks: List<SpotifyTrackMeta>,
        collectionTitle: String,
    ) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        val maxTracks = effectiveQueueCap().coerceAtMost(25)
        val trimmed = tracks.take(maxTracks)
        if (trimmed.isEmpty()) {
            addSystemMessage("No Spotify tracks loaded on screen. Scroll down and try again.")
            return
        }
        addSystemMessage("Adding Spotify $collectionTitle to queue…")
        playlistQueueJob?.cancel()
        playlistQueueJob = viewModelScope.launch(Dispatchers.IO) {
            enqueueResolvedSpotifyTracks(
                targetRoomCode = targetRoomCode,
                tracks = trimmed,
                collectionTitle = collectionTitle,
            )
        }
    }

    private suspend fun enqueueResolvedSpotifyTracks(
        targetRoomCode: String,
        tracks: List<SpotifyTrackMeta>,
        collectionTitle: String?,
    ) {
        if (tracks.size == 1) {
            val track = tracks.first()
            val matched = SpotifyResolver.matchTrackToYoutube(track)
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (matched == null) {
                    addSystemMessage("Couldn't match Spotify track: ${track.title}")
                    return@withContext
                }
                markSpotifyVideo(matched.videoId)
                cacheVideoTitle(matched.videoId, matched.displayTitle)
                when (addToQueue(matched.videoId)) {
                    QueueAddResult.ADDED ->
                        addSystemMessage("Added from Spotify: ${matched.displayTitle}")
                    QueueAddResult.ALREADY_IN_QUEUE ->
                        addSystemMessage("Song is already in the queue")
                    QueueAddResult.QUEUE_FULL ->
                        addSystemMessage("Queue is full (max ${effectiveQueueCap()} songs)")
                }
            }
            return
        }

        val matched = SpotifyResolver.matchTracksParallel(tracks)
        withContext(Dispatchers.Main) {
            if (_activeRoom.value?.code != targetRoomCode) return@withContext
            if (matched.isEmpty()) {
                addSystemMessage("Couldn't add Spotify playlist to queue")
                return@withContext
            }
            markSpotifyVideos(matched.map { it.videoId })
            matched.forEach { cacheVideoTitle(it.videoId, it.displayTitle) }
            addManyToQueue(matched.map { it.videoId }, replaceExisting = false)
            val label = collectionTitle?.takeIf { it.isNotBlank() } ?: "Spotify Playlist"
            addSystemMessage("Added from Spotify: $label (${matched.size} songs)")
        }
    }

    /** Matches a single Spotify track metadata entry and loads it immediately in sync. */
    fun loadSpotifyTrackMeta(
        track: SpotifyTrackMeta,
        onPlayVideo: (String) -> Unit,
    ) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        addSystemMessage("Matching Spotify track: ${track.title}…")
        playlistLoadJob?.cancel()
        playlistLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val matched = SpotifyResolver.matchTrackToYoutube(track)
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (matched == null) {
                    addSystemMessage("Couldn't match Spotify track: ${track.title}")
                    return@withContext
                }
                markSpotifyVideo(matched.videoId)
                cacheVideoTitle(matched.videoId, matched.displayTitle)
                loadVideo(matched.videoId)
                onPlayVideo(matched.videoId)
                addSystemMessage("Spotify: ${matched.displayTitle}")
            }
        }
    }

    /** Matches a single Spotify track metadata entry and adds it to the shared room queue. */
    fun addSpotifyTrackMetaToQueue(track: SpotifyTrackMeta) {
        val targetRoomCode = _activeRoom.value?.code ?: return
        playlistQueueJob?.cancel()
        playlistQueueJob = viewModelScope.launch(Dispatchers.IO) {
            val matched = SpotifyResolver.matchTrackToYoutube(track)
            withContext(Dispatchers.Main) {
                if (_activeRoom.value?.code != targetRoomCode) return@withContext
                if (matched == null) {
                    addSystemMessage("Couldn't match Spotify track: ${track.title}")
                    return@withContext
                }
                markSpotifyVideo(matched.videoId)
                cacheVideoTitle(matched.videoId, matched.displayTitle)
                when (addToQueue(matched.videoId)) {
                    QueueAddResult.ADDED ->
                        addSystemMessage("Added from Spotify: ${matched.displayTitle}")
                    QueueAddResult.ALREADY_IN_QUEUE ->
                        addSystemMessage("Song is already in the queue")
                    QueueAddResult.QUEUE_FULL ->
                        addSystemMessage("Queue is full (max ${effectiveQueueCap()} songs)")
                }
            }
        }
    }

    /** Loads a song directly from native Spotify/Music search with zero extra lookup latency. */
    fun loadSearchMusicSong(
        song: MusicSearchResult,
        onPlayVideo: (String) -> Unit,
    ) {
        val label = if (song.subtitle.isNotBlank()) {
            "${song.title} — ${song.subtitle.substringBefore('•').trim()}"
        } else {
            song.title
        }
        markSpotifyVideo(song.videoId)
        cacheVideoTitle(song.videoId, label.take(120))
        loadVideo(song.videoId)
        onPlayVideo(song.videoId)
        addSystemMessage("Playing: ${label.take(90)}")
    }

    /** Adds a song directly from native Spotify/Music search to the shared room queue. */
    fun addSearchMusicSongToQueue(song: MusicSearchResult) {
        val label = if (song.subtitle.isNotBlank()) {
            "${song.title} — ${song.subtitle.substringBefore('•').trim()}"
        } else {
            song.title
        }
        markSpotifyVideo(song.videoId)
        cacheVideoTitle(song.videoId, label.take(120))
        when (addToQueue(song.videoId)) {
            QueueAddResult.ADDED -> addSystemMessage("Added to queue: ${label.take(90)}")
            QueueAddResult.ALREADY_IN_QUEUE -> addSystemMessage("Song is already in the queue")
            QueueAddResult.QUEUE_FULL -> addSystemMessage("Queue is full (max ${effectiveQueueCap()} songs)")
        }
    }

    fun removeFromQueue(videoId: String) {
        val updated = _videoQueue.value.filterNot { it == videoId }
        _videoQueue.value = updated
        client?.sendQueue(updated)
    }

    /** Reorders the shared room queue while preserving any items added concurrently during drag. */
    fun reorderQueue(newOrder: List<String>) {
        val current = _videoQueue.value
        if (current.size <= 1 || newOrder.isEmpty()) return
        val currentSet = current.toSet()
        val reordered = newOrder.filter { it in currentSet }.distinct()
        val reorderedSet = reordered.toSet()
        val merged = reordered + current.filterNot { it in reorderedSet }
        if (merged == current) return
        _videoQueue.value = merged
        client?.sendQueue(merged)
    }

    fun clearQueue() {
        playlistQueueJob?.cancel()
        playlistQueueJob = null
        if (_videoQueue.value.isEmpty()) return
        _videoQueue.value = emptyList()
        client?.sendQueue(emptyList())
    }

    /** Atomically removes a chosen video from the queue and loads it for both phones. */
    fun playFromQueue(videoId: String, startPosSec: Double = 0.0) {
        if (videoId.isBlank()) return
        val updatedQueue = _videoQueue.value.filterNot { it == videoId }
        _videoQueue.value = updatedQueue
        switchCurrentVideo(videoId)
        client?.sendLoadWithQueue(videoId, updatedQueue, startPosSec = startPosSec)
    }

    internal fun playNextFromQueue(startMsFor: (String) -> Long): QueueAdvance? {
        val queue = _videoQueue.value
        if (queue.isEmpty()) return null
        val next = QueueAdvance.select(queue, _currentVideoId.value, startMsFor)
        if (next == null) {
            _videoQueue.value = emptyList()
            client?.sendQueue(emptyList())
            return null
        }
        _videoQueue.value = next.remaining
        switchCurrentVideo(next.videoId)
        client?.sendNextWithQueue(next.videoId, next.remaining, startPosSec = next.startSeconds)
        return next
    }

    fun playPreviousFromHistory(): String? {
        val hist = _videoHistory.value
        if (hist.isEmpty()) return null
        val prev = hist.last()
        val cur = _currentVideoId.value
        _videoHistory.value = hist.dropLast(1)
        val updatedQueue = if (cur.isNotBlank() && cur != prev) {
            (listOf(cur) + _videoQueue.value).distinct().take(effectiveQueueCap()).also { _videoQueue.value = it }
        } else {
            _videoQueue.value
        }
        _currentVideoId.value = prev
        resolveVideoTitle(prev)
        client?.sendPreviousWithQueue(prev, updatedQueue)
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

    fun sendCrossfade(mode: Int, seconds: Int, style: Int = AppSettingsStore.getDjMixStyle(getApplication())) {
        val clampedMode = CrossfadeMode.coerce(mode)
        val clampedSec = CrossfadeMode.clampSeconds(seconds)
        val clampedStyle = DjMixStyle.coerce(style)
        _roomCrossfade.value = Triple(clampedMode, clampedSec, clampedStyle)
        client?.sendCrossfade(clampedMode, clampedSec, clampedStyle)
    }

    fun sendAudioPrefs(autoDuck: Boolean, volumeNorm: Boolean, bluetoothMic: Boolean) {
        _roomAudioPrefs.value = Triple(autoDuck, volumeNorm, bluetoothMic)
        client?.sendAudioPrefs(autoDuck, volumeNorm, bluetoothMic)
    }

    fun refresh() {
        client?.refresh()
    }

    private fun stopClient(onCleanupDone: (() -> Unit)? = null) {
        val existing = client
        client = null
        if (existing != null) {
            existing.stop(onCleanupDone)
        } else {
            onCleanupDone?.invoke()
        }
    }

    override fun onCleared() {
        nameSyncJob?.cancel()
        playlistLoadJob?.cancel()
        playlistQueueJob?.cancel()
        fastDataRoomCode = ""
        fastDataSender = null
        fastPingMsProvider = null
        onRemoteDjPacket = null
        stopClient()
        adminControls.close()
        deviceTracker.close()
        updateManager.close()
        googleSync.close()
        super.onCleared()
    }
}
