package com.watchparty.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.watchparty.app.core.chat.ChatControlEvent
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.MessageStatus
import com.watchparty.app.core.voice.AgoraDataPacket
import com.watchparty.app.core.voice.AgoraDataSyncCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class Peer(
    val id: String,
    val name: String,
    val lastSeen: Long,
    val voiceActive: Boolean = false,
)

data class ChatMsg(
    val id: String,
    val name: String,
    val text: String,
    val ts: Long,
    val mine: Boolean,
    val status: MessageStatus = MessageStatus.DELIVERED,
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val starred: Boolean = false,
    val reactions: Map<String, List<String>> = emptyMap(),
    val voiceLocalPath: String? = null,
    val voiceRemoteUrl: String? = null,
    val voiceDurationSec: Int = 0,
    val senderUid: String = "",
)

data class ReactionEvent(
    val id: String,
    val emoji: String,
    val name: String,
    val mine: Boolean,
    val ts: Long,
)

sealed interface PlayerCmd {
    data class Load(val videoId: String, val by: String, val t: Double = 0.0) : PlayerCmd
    data class Play(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Pause(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Seek(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Previous(val videoId: String, val by: String) : PlayerCmd
    data class Next(val videoId: String, val by: String, val t: Double = 0.0) : PlayerCmd
    data class Sync(
        val videoId: String,
        val t: Double,
        val playing: Boolean,
        val ts: Long,
        val by: String,
        /** Set by the VM when this heartbeat introduced a video we didn't have. */
        val newVideo: Boolean = false,
    ) : PlayerCmd
}

/**
 * Private real-time Watch Party room sync powered 100% by Google Firebase Firestore.
 *
 * Syncs playback (load/play/pause/seek/prev/next/drift-sync), shared watch queue,
 * live emoji reactions, online presence, room chat, and Home-screen "In room now"
 * status strictly between verified member emails in `/rooms/{roomCode}`.
 */
class RoomClient(
    private val firestore: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val roomCode: String,
    private val memberEmails: List<String>,
    private val clientId: String,
    private val displayName: String,
    private val onPeers: (List<Peer>) -> Unit,
    private val onChat: (List<ChatMsg>) -> Unit,
    private val onPlayer: (PlayerCmd) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onPeerJoined: (String) -> Unit = {},
    private val onQueue: (List<String>) -> Unit = {},
    private val onReaction: (ReactionEvent) -> Unit = {},
    private val onChatCleared: (Long) -> Unit = {},
    private val onMusicVolume: (Float) -> Unit = {},
    private val onCrossfade: (Int, Int, Int) -> Unit = { _, _, _ -> },
    private val onAudioPrefs: (autoDuck: Boolean, volumeNorm: Boolean, bluetoothMic: Boolean) -> Unit = { _, _, _ -> },
    private val initialAutoDuck: Boolean = false,
    private val initialVolumeNorm: Boolean = false,
    private val initialBluetoothMic: Boolean = true,
    private val onControl: (ChatControlEvent, senderUid: String, senderClientId: String, mine: Boolean) -> Unit = { _, _, _, _ -> },
    private val onMessageAcked: (msgId: String, status: MessageStatus) -> Unit = { _, _ -> },
    private val isGroupRoom: Boolean = false,
    private val onFastPacket: (String) -> Boolean = { false },
    private val oneWayLatencyMs: () -> Int = { 30 },
) {
    companion object {
        private const val TAG = "WatchPartyRoomFS"
        private const val PRESENCE_INTERVAL_MS = 25_000L
        private const val PRESENCE_TTL_MS = 75_000L
        private const val STALE_PEER_CLEANUP_MS = 180_000L
        private const val PEER_PRUNE_INTERVAL_MS = 15_000L
        private const val SYNC_THROTTLE_MS = 12_000L
        private const val MAX_QUEUE_SIZE = 50
        private const val MAX_MSG_LEN = 500
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private data class PendingPlayback(
        val videoId: String,
        val playing: Boolean,
        val position: Double,
        val action: String,
        val queue: List<String>? = null,
    )

    private data class TrackedPeer(
        val id: String,
        val name: String,
        val online: Boolean,
        val voiceActive: Boolean,
        val remoteLastSeenMs: Long,
        val localFreshUntilElapsedMs: Long,
    )

    private val cleanRoomCode = roomCode.trim().uppercase()
    private val safeDisplayName = displayName.trim().take(48).ifBlank { "Guest" }
    private val distinctMemberCount = memberEmails.map { it.trim().lowercase() }.distinct().size
    private val roomRef: DocumentReference = firestore.collection("rooms").document(cleanRoomCode)
    private val peerRef: DocumentReference = roomRef.collection("peers").document(clientId)
    private val invitePresenceRef: DocumentReference? = when {
        isGroupRoom -> firestore.collection("groupInvites").document(cleanRoomCode)
        distinctMemberCount == 2 -> firestore.collection("pairInvites").document(cleanRoomCode)
        else -> null
    }
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var connectJob: Job? = null
    private var roomListener: ListenerRegistration? = null
    private var peersListener: ListenerRegistration? = null
    private var messagesListener: ListenerRegistration? = null
    private var presenceJob: Job? = null
    private var prunePeersJob: Job? = null

    @Volatile
    private var localVoiceActive = false

    @Volatile
    private var serverClockOffsetMs: Long? = null

    @Volatile
    private var lastClockCalibratedActionSeq: Long = -1L

    @Volatile
    private var lastClockSeenVolumeSeq: Long = -1L

    @Volatile
    private var lastClockSeenCrossfadeSeq: Long = -1L

    @Volatile
    private var lastClockSeenAudioPrefsSeq: Long = -1L

    @Volatile
    private var lastClockSeenClearedAt: Long = -1L

    private val seenControlDocIds = HashSet<String>()
    private var initialMessagesSnapshotPending = true

    @Volatile
    private var running = false

    @Volatile
    private var roomReady = false

    @Volatile
    private var currentVid = ""

    @Volatile
    private var lastT = 0.0

    @Volatile
    private var lastPlaying = false

    @Volatile
    private var lastSyncWriteAt = 0L

    @Volatile
    private var chatClearedAtMs = 0L

    private val stateLock = Any()
    private val roomWriteMutex = Mutex()
    private val peerWriteMutex = Mutex()

    private val seqCounter = AtomicLong(System.currentTimeMillis() * 10L)
    private var initializedRoomSnap = false
    private var initializedPeers = false
    private var lastHandledActionKey = ""
    private var lastHandledReactionId = ""
    private var lastHandledVolumeSeq = 0L
    private var lastHandledLiveVolumeSeq = 0L
    private var lastHandledCrossfadeSeq = 0L
    private var lastHandledAudioPrefsSeq = 0L
    private var lastHandledQueueSeq = 0L
    private var lastFastQueueGraceUntilMs = 0L
    private var lastEmittedQueue: List<String> = emptyList()
    private var lastServerQueue: List<String> = emptyList()
    private var inFlightQueueWrites = 0
    private val knownPeerIds = HashSet<String>()
    private val handledFastActionKeys = LinkedHashSet<String>()
    private val handledFastReactionIds = LinkedHashSet<String>()
    private val lastFastCmdSeqByPeer = HashMap<String, Long>()

    private val peerLock = Any()
    private val trackedPeers = HashMap<String, TrackedPeer>()

    private data class PendingChat(
        val msgId: String,
        val text: String,
        val ts: Long,
    )

    private data class PendingVoiceNote(
        val msgId: String,
        val durationSec: Int,
        val label: String,
        val localPath: String,
        val ts: Long,
    )

    private val pendingLock = Any()
    private var pendingPlayback: PendingPlayback? = null
    private var pendingQueue: List<String>? = null
    private var pendingVolume: Float? = null
    private var pendingCrossfade: Triple<Int, Int, Int>? = null
    private var pendingAudioPrefs: Triple<Boolean, Boolean, Boolean>? = null
    private val pendingChats = ArrayDeque<PendingChat>()
    private val pendingVoiceNotes = ArrayDeque<PendingVoiceNote>()

    private fun serverNowMs(): Long =
        System.currentTimeMillis() - (serverClockOffsetMs ?: 0L)

    /**
     * Always generates a strictly increasing sequence number above both local wall-clock
     * and any remote peer's `actionSeq`, eliminating dropped events on clock-skewed phones.
     */
    private fun nextSeq(): Long {
        val nowBase = System.currentTimeMillis() * 10L
        while (true) {
            val prev = seqCounter.get()
            val next = if (nowBase > prev) nowBase else prev + 1L
            if (seqCounter.compareAndSet(prev, next)) return next
        }
    }

    private fun bumpSeqAbove(remoteSeq: Long) {
        if (remoteSeq <= 0L) return
        while (true) {
            val prev = seqCounter.get()
            if (prev >= remoteSeq) return
            if (seqCounter.compareAndSet(prev, remoteSeq)) return
        }
    }

    fun nextClientSeq(): Long = nextSeq()

    fun bumpFastSeqAbove(remoteSeq: Long) = bumpSeqAbove(remoteSeq)

    private fun recordBoundedKey(set: LinkedHashSet<String>, key: String) {
        if (key in set) return
        if (set.size >= 64) {
            val it = set.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        set.add(key)
    }

    fun start() {
        if (running) return
        running = true
        beginConnect()
    }

    fun retryConnect() {
        if (!running) {
            start()
            return
        }
        roomReady = false
        initializedPeers = false
        roomListener?.remove(); roomListener = null
        peersListener?.remove(); peersListener = null
        messagesListener?.remove(); messagesListener = null
        presenceJob?.cancel(); presenceJob = null
        prunePeersJob?.cancel(); prunePeersJob = null
        beginConnect()
    }

    private fun beginConnect() {
        postMain {
            onStatus("Connecting…")
            onPeers(listOf(Peer(clientId, safeDisplayName, System.currentTimeMillis(), localVoiceActive)))
        }

        connectJob?.cancel()
        connectJob = scope.launch {
            val uid = auth.currentUser?.uid
            if (uid.isNullOrBlank()) {
                postMain { onStatus("Sign in required") }
                return@launch
            }

            val ok = ensureRoomExists()
            if (!running) return@launch
            if (!ok) {
                postMain { onStatus("Connection error") }
                return@launch
            }

            roomReady = true
            postMain { onStatus("Connected") }

            attachRoomListener()
            attachPeersListener()
            attachMessagesListener()
            startPresenceLoop(uid)
            startPeerPruneLoop()
            flushPendingActions()
        }
    }

    private fun flushPendingActions() {
        val play: PendingPlayback?
        val queue: List<String>?
        val vol: Float?
        val cf: Triple<Int, Int, Int>?
        val ap: Triple<Boolean, Boolean, Boolean>?
        val chats: List<PendingChat>
        val voiceNotes: List<PendingVoiceNote>
        synchronized(pendingLock) {
            play = pendingPlayback
            pendingPlayback = null
            queue = pendingQueue
            pendingQueue = null
            vol = pendingVolume
            pendingVolume = null
            cf = pendingCrossfade
            pendingCrossfade = null
            ap = pendingAudioPrefs
            pendingAudioPrefs = null
            chats = pendingChats.toList()
            pendingChats.clear()
            voiceNotes = pendingVoiceNotes.toList()
            pendingVoiceNotes.clear()
        }
        play?.let { updatePlayback(it.videoId, it.playing, it.position, it.action, it.queue) }
        queue?.let { sendQueue(it) }
        vol?.let { sendMusicVolume(it) }
        cf?.let { (mode, sec, style) -> sendCrossfade(mode, sec, style) }
        ap?.let { (ad, vn, bm) -> sendAudioPrefs(ad, vn, bm) }
        val uid = auth.currentUser?.uid
        if (!uid.isNullOrBlank()) {
            chats.forEach { deliverChat(it.msgId, it.text, it.ts, uid) }
            voiceNotes.forEach { deliverVoiceNote(it.msgId, it.durationSec, it.label, it.localPath, it.ts, uid) }
        }
    }

    private suspend fun ensureRoomExists(): Boolean {
        val normalizedMembers = memberEmails
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .take(12)
        if (normalizedMembers.isEmpty()) return false

        val initialPayload = hashMapOf<String, Any>(
            "roomCode" to cleanRoomCode,
            "memberEmails" to normalizedMembers,
            "videoId" to "",
            "playing" to false,
            "position" to 0.0,
            "action" to "init",
            "actionSeq" to nextSeq(),
            "actionBy" to clientId,
            "actionAt" to System.currentTimeMillis(),
            "queue" to emptyList<String>(),
            "lastReactionId" to "",
            "lastReactionEmoji" to "",
            "lastReactionName" to "",
            "lastReactionBy" to "",
            "chatClearedAt" to 0L,
            "musicVolume" to 1.0,
            "volumeSeq" to 0L,
            "volumeBy" to "",
            "crossfadeMode" to CrossfadeMode.AUTOMATIC,
            "crossfadeSeconds" to CrossfadeMode.DEFAULT_MANUAL_SECONDS,
            "crossfadeStyle" to DjMixStyle.BASS_SWAP,
            "crossfadeSeq" to 0L,
            "crossfadeBy" to "",
            "autoDuckEnabled" to initialAutoDuck,
            "volumeNormalizationEnabled" to initialVolumeNorm,
            "bluetoothMicEnabled" to initialBluetoothMic,
            "audioPrefsSeq" to 0L,
            "audioPrefsBy" to "",
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
        )

        // Check existence first to avoid polluting local cache with a rejected set() on existing rooms.
        try {
            val existing = roomRef.get().await()
            if (existing.exists()) return true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // May fail on non-existent doc due to security rule reading resource.data.memberEmails; proceed to create.
        }

        try {
            roomRef.set(initialPayload).await()
            return true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return try {
                val snap = roomRef.get().await()
                snap.exists()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                logFirestoreError(err, FirestoreOperationType.GET, "rooms/$cleanRoomCode")
                false
            }
        }
    }

    private fun attachRoomListener() {
        roomListener?.remove()
        roomListener = roomRef.addSnapshotListener { snap, error ->
            if (!running) return@addSnapshotListener
            if (error != null) {
                logFirestoreError(error, FirestoreOperationType.GET, "rooms/$cleanRoomCode")
                postMain { onStatus("Reconnecting…") }
                return@addSnapshotListener
            }
            if (snap == null || !snap.exists()) return@addSnapshotListener

            postMain { onStatus("Connected") }
            handleRoomSnapshot(snap)
        }
    }

    private fun handleRoomSnapshot(snap: DocumentSnapshot) {
        if (snap.metadata.hasPendingWrites()) return

        val videoId = snap.getString("videoId").orEmpty().trim()
        val playing = snap.getBoolean("playing") ?: false
        val pos = (snap.getDouble("position") ?: 0.0).coerceAtLeast(0.0)
        val action = snap.getString("action").orEmpty()
        val actionSeq = snap.getLong("actionSeq") ?: 0L
        val actionBy = snap.getString("actionBy").orEmpty()
        val actionAt = snap.getLong("actionAt") ?: System.currentTimeMillis()
        val serverUpdatedMs = snap.getTimestamp("updatedAt")?.toDate()?.time
        val clearedAt = snap.getLong("chatClearedAt") ?: 0L

        bumpSeqAbove(actionSeq)

        if (clearedAt > chatClearedAtMs) {
            chatClearedAtMs = clearedAt
            postMain { onChatCleared(clearedAt) }
        }

        val rawQueue = (snap.get("queue") as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.take(MAX_QUEUE_SIZE)
            ?: emptyList()

        val reactionId = snap.getString("lastReactionId").orEmpty()
        val reactionEmoji = snap.getString("lastReactionEmoji").orEmpty()
        val reactionName = snap.getString("lastReactionName").orEmpty().ifBlank { "Friend" }
        val reactionBy = snap.getString("lastReactionBy").orEmpty()

        val hasMusicVolume = snap.contains("musicVolume")
        val remoteVol = (snap.getDouble("musicVolume") ?: 1.0).toFloat().coerceIn(0f, 1f)
        val volumeSeq = snap.getLong("volumeSeq") ?: 0L
        val volumeBy = snap.getString("volumeBy").orEmpty()
        bumpSeqAbove(volumeSeq)

        val hasCrossfade = snap.contains("crossfadeMode") || snap.contains("crossfadeSeconds") || snap.contains("crossfadeStyle")
        val remoteCfMode = CrossfadeMode.coerce((snap.getLong("crossfadeMode") ?: CrossfadeMode.AUTOMATIC.toLong()).toInt())
        val remoteCfSec = CrossfadeMode.clampSeconds((snap.getLong("crossfadeSeconds") ?: CrossfadeMode.DEFAULT_MANUAL_SECONDS.toLong()).toInt())
        val remoteCfStyle = DjMixStyle.coerce((snap.getLong("crossfadeStyle") ?: DjMixStyle.BASS_SWAP.toLong()).toInt())
        val crossfadeSeq = snap.getLong("crossfadeSeq") ?: 0L
        val crossfadeBy = snap.getString("crossfadeBy").orEmpty()
        bumpSeqAbove(crossfadeSeq)

        val hasAudioPrefs = snap.contains("autoDuckEnabled") ||
            snap.contains("volumeNormalizationEnabled") ||
            snap.contains("bluetoothMicEnabled")
        val remoteAutoDuck = snap.getBoolean("autoDuckEnabled") ?: initialAutoDuck
        val remoteVolumeNorm = snap.getBoolean("volumeNormalizationEnabled") ?: initialVolumeNorm
        val remoteBluetoothMic = snap.getBoolean("bluetoothMicEnabled") ?: initialBluetoothMic
        val audioPrefsSeq = snap.getLong("audioPrefsSeq") ?: 0L
        val audioPrefsBy = snap.getString("audioPrefsBy").orEmpty()
        bumpSeqAbove(audioPrefsSeq)

        val now = System.currentTimeMillis()
        val unrelatedUnchanged =
            (lastClockSeenVolumeSeq == -1L || volumeSeq == lastClockSeenVolumeSeq) &&
                (lastClockSeenCrossfadeSeq == -1L || crossfadeSeq == lastClockSeenCrossfadeSeq) &&
                (lastClockSeenAudioPrefsSeq == -1L || audioPrefsSeq == lastClockSeenAudioPrefsSeq) &&
                (lastClockSeenClearedAt == -1L || clearedAt == lastClockSeenClearedAt)
        if (actionBy == clientId &&
            serverUpdatedMs != null &&
            actionAt > 0L &&
            actionSeq > lastClockCalibratedActionSeq &&
            !snap.metadata.isFromCache &&
            unrelatedUnchanged
        ) {
            val candidateOffset = actionAt - serverUpdatedMs
            if (kotlin.math.abs(candidateOffset) <= 10L * 60_000L) {
                lastClockCalibratedActionSeq = actionSeq
                serverClockOffsetMs = candidateOffset
            }
        }
        lastClockSeenVolumeSeq = volumeSeq
        lastClockSeenCrossfadeSeq = crossfadeSeq
        lastClockSeenAudioPrefsSeq = audioPrefsSeq
        lastClockSeenClearedAt = clearedAt
        val refNow = serverNowMs()
        val actionKey = "$actionSeq:$actionBy:$action"

        var queueChangedToEmit: List<String>? = null
        var isInitial = false
        var shouldEmitInitialVideo = false
        var initialAdjT = 0.0
        var shouldEmitVolume = false
        var shouldEmitCrossfade = false
        var shouldEmitAudioPrefs = false
        var reactionEvent: ReactionEvent? = null
        var playerCmdToEmit: PlayerCmd? = null

        synchronized(stateLock) {
            val prevServerQueue = lastServerQueue
            lastServerQueue = rawQueue
            val serverQueueChanged = rawQueue != prevServerQueue
            val underFastGrace = SystemClock.elapsedRealtime() < lastFastQueueGraceUntilMs
            val supersededByNewerAction = (action == "load" || action == "next" || action == "prev") &&
                actionSeq in 1 until lastHandledQueueSeq
            if (inFlightQueueWrites == 0 &&
                rawQueue != lastEmittedQueue &&
                (!underFastGrace || serverQueueChanged) &&
                !supersededByNewerAction
            ) {
                lastEmittedQueue = rawQueue
                queueChangedToEmit = rawQueue
            }

            if (!initializedRoomSnap) {
                initializedRoomSnap = true
                isInitial = true
                lastHandledReactionId = reactionId
                if (hasMusicVolume && volumeSeq >= lastHandledVolumeSeq) {
                    lastHandledVolumeSeq = volumeSeq
                    lastHandledLiveVolumeSeq = maxOf(lastHandledLiveVolumeSeq, volumeSeq)
                    shouldEmitVolume = true
                }
                if (hasCrossfade && crossfadeSeq > 0L && crossfadeSeq >= lastHandledCrossfadeSeq) {
                    lastHandledCrossfadeSeq = crossfadeSeq
                    shouldEmitCrossfade = true
                }
                if (hasAudioPrefs && audioPrefsSeq > 0L && audioPrefsSeq >= lastHandledAudioPrefsSeq) {
                    lastHandledAudioPrefsSeq = audioPrefsSeq
                    shouldEmitAudioPrefs = true
                }
                if (handledFastActionKeys.isEmpty()) {
                    lastHandledActionKey = actionKey
                    if (videoId.isNotBlank() && actionBy != clientId) {
                        currentVid = videoId
                        lastPlaying = playing
                        val refMs = serverUpdatedMs ?: actionAt
                        val elapsedSec = if (playing) ((refNow - refMs).coerceIn(0L, 30_000L) / 1000.0) else 0.0
                        val adjT = (pos + elapsedSec).coerceAtLeast(0.0)
                        lastT = adjT
                        initialAdjT = adjT
                        shouldEmitInitialVideo = true
                    }
                }
            } else {
                if (hasMusicVolume && volumeSeq > lastHandledVolumeSeq) {
                    lastHandledVolumeSeq = volumeSeq
                    lastHandledLiveVolumeSeq = maxOf(lastHandledLiveVolumeSeq, volumeSeq)
                    if (volumeBy != clientId) {
                        shouldEmitVolume = true
                    }
                }
                if (hasCrossfade && crossfadeSeq > lastHandledCrossfadeSeq) {
                    lastHandledCrossfadeSeq = crossfadeSeq
                    if (crossfadeBy != clientId) {
                        shouldEmitCrossfade = true
                    }
                }
                if (hasAudioPrefs && audioPrefsSeq > lastHandledAudioPrefsSeq) {
                    lastHandledAudioPrefsSeq = audioPrefsSeq
                    if (audioPrefsBy != clientId) {
                        shouldEmitAudioPrefs = true
                    }
                }

                if (reactionId.isNotBlank() &&
                    reactionId != lastHandledReactionId &&
                    reactionId !in handledFastReactionIds
                ) {
                    lastHandledReactionId = reactionId
                    recordBoundedKey(handledFastReactionIds, reactionId)
                    if (reactionBy != clientId && reactionEmoji.isNotBlank()) {
                        reactionEvent = ReactionEvent(
                            id = reactionId,
                            emoji = reactionEmoji,
                            name = reactionName,
                            mine = false,
                            ts = now,
                        )
                    }
                }

                // If local cache initially had empty videoId and server later delivers an active video, always sync it.
                val alreadyFastHandled = actionKey in handledFastActionKeys ||
                    actionSeq < (lastFastCmdSeqByPeer[actionBy] ?: 0L)
                if (actionKey == lastHandledActionKey || alreadyFastHandled) {
                    if (actionKey == lastHandledActionKey && videoId.isNotBlank() && currentVid.isBlank() && actionBy != clientId) {
                        currentVid = videoId
                        lastPlaying = playing
                        val refMs = serverUpdatedMs ?: actionAt
                        val elapsedSec = if (playing) ((refNow - refMs).coerceIn(0L, 30_000L) / 1000.0) else 0.0
                        val adjT = (pos + elapsedSec).coerceAtLeast(0.0)
                        lastT = adjT
                        playerCmdToEmit = PlayerCmd.Sync(videoId, adjT, playing, now, actionBy)
                    }
                } else {
                    lastHandledActionKey = actionKey
                    if (actionBy != clientId && action != "init") {
                        if (videoId.isNotBlank()) currentVid = videoId
                        lastPlaying = playing
                        // Keep live latency compensation tightly bounded so phone clock skew never causes jumps.
                        val refMs = serverUpdatedMs ?: actionAt
                        val elapsedSec = if (playing) ((refNow - refMs).coerceIn(0L, 4_000L) / 1000.0) else 0.0
                        val adjT = (pos + elapsedSec).coerceAtLeast(0.0)
                        lastT = adjT

                        playerCmdToEmit = when (action) {
                            "load" -> if (videoId.isNotBlank()) PlayerCmd.Load(videoId, actionBy, t = adjT) else null
                            "play" -> PlayerCmd.Play(adjT, now, actionBy)
                            "pause" -> PlayerCmd.Pause(pos, now, actionBy)
                            "seek" -> PlayerCmd.Seek(pos, now, actionBy)
                            "prev" -> if (videoId.isNotBlank()) PlayerCmd.Previous(videoId, actionBy) else null
                            "next" -> if (videoId.isNotBlank()) PlayerCmd.Next(videoId, actionBy, t = pos.coerceAtLeast(0.0)) else null
                            "sync" -> if (videoId.isNotBlank()) PlayerCmd.Sync(videoId, adjT, playing, now, actionBy) else null
                            else -> null
                        }
                    }
                }
            }
        }

        queueChangedToEmit?.let { q -> postMain { onQueue(q) } }
        if (shouldEmitVolume) {
            postMain { onMusicVolume(remoteVol) }
        }
        if (shouldEmitCrossfade) {
            postMain { onCrossfade(remoteCfMode, remoteCfSec, remoteCfStyle) }
        }
        if (shouldEmitAudioPrefs) {
            postMain { onAudioPrefs(remoteAutoDuck, remoteVolumeNorm, remoteBluetoothMic) }
        }
        if (isInitial) {
            if (shouldEmitInitialVideo) {
                postMain { onPlayer(PlayerCmd.Sync(videoId, initialAdjT, playing, now, actionBy)) }
            }
            return
        }
        reactionEvent?.let { ev -> postMain { onReaction(ev) } }
        playerCmdToEmit?.let { cmd -> postMain { onPlayer(cmd) } }
    }

    private fun attachPeersListener() {
        peersListener?.remove()
        peersListener = roomRef.collection("peers")
            .orderBy("lastSeenMs", Query.Direction.DESCENDING)
            .limit(20)
            .addSnapshotListener { snapshot, error ->
                if (!running) return@addSnapshotListener
                if (error != null) {
                    logFirestoreError(error, FirestoreOperationType.LIST, "rooms/$cleanRoomCode/peers")
                    return@addSnapshotListener
                }
                val docs = snapshot?.documents.orEmpty()
                val nowWall = System.currentTimeMillis()
                val elapsedNow = SystemClock.elapsedRealtime()
                val myUid = auth.currentUser?.uid.orEmpty()

                // Calibrate local-to-Firestore clock offset using our own committed peer doc,
                // and compute the freshest server timestamp across the snapshot as fallback.
                var maxServerTs = 0L
                for (doc in docs) {
                    val serverTs = doc.getTimestamp("updatedAt")?.toDate()?.time
                    if (serverTs != null && serverTs > maxServerTs) {
                        maxServerTs = serverTs
                    }
                    val cid = doc.getString("clientId") ?: doc.id
                    if (cid == clientId && serverTs != null && !doc.metadata.hasPendingWrites()) {
                        val myLastSeen = doc.getLong("lastSeenMs") ?: 0L
                        if (myLastSeen > 0L) {
                            serverClockOffsetMs = myLastSeen - serverTs
                        }
                    }
                }
                val refServerNow = when {
                    serverClockOffsetMs != null -> serverNowMs()
                    maxServerTs > 0L -> maxServerTs
                    else -> nowWall
                }

                val seenIds = HashSet<String>()
                val newlyJoined = ArrayList<String>()
                val staleOwnPeerIds = ArrayList<String>()

                synchronized(peerLock) {
                    for (doc in docs) {
                        val cid = doc.getString("clientId") ?: doc.id
                        if (cid == clientId) continue
                        seenIds.add(cid)

                        val docUid = doc.getString("uid").orEmpty()
                        val online = doc.getBoolean("online") ?: false
                        val voiceActive = doc.getBoolean("voiceActive") ?: false
                        val remoteLastSeen = doc.getLong("lastSeenMs") ?: 0L
                        val serverUpdatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time
                        val name = doc.getString("name")?.takeIf { it.isNotBlank() } ?: "Friend"
                        val prev = trackedPeers[cid]

                        // Clock-skew-proof & monotonic freshness window:
                        // - Any live change in heartbeat/voice/online refreshes full local TTL.
                        // - On first sight, measure age using server timestamps relative to calibrated server now.
                        val freshUntilElapsed = when {
                            !online -> 0L
                            prev != null && (
                                remoteLastSeen != prev.remoteLastSeenMs ||
                                    voiceActive != prev.voiceActive ||
                                    !prev.online
                                ) -> elapsedNow + PRESENCE_TTL_MS
                            prev != null -> prev.localFreshUntilElapsedMs
                            serverUpdatedMs != null -> {
                                val ageMs = (refServerNow - serverUpdatedMs).coerceAtLeast(0L)
                                if (ageMs < PRESENCE_TTL_MS) {
                                    elapsedNow + (PRESENCE_TTL_MS - ageMs)
                                } else {
                                    0L
                                }
                            }
                            abs(nowWall - remoteLastSeen) < PRESENCE_TTL_MS -> elapsedNow + PRESENCE_TTL_MS
                            else -> 0L
                        }

                        // Auto-clean abandoned peer docs created by our own previous crashes/force-closes
                        // so the peers subcollection never clogs up (only if stale > 3 minutes).
                        if (myUid.isNotBlank() && docUid == myUid) {
                            val staleByServer = serverUpdatedMs != null &&
                                (refServerNow - serverUpdatedMs) > STALE_PEER_CLEANUP_MS
                            val staleByWall = serverUpdatedMs == null &&
                                remoteLastSeen > 0L &&
                                (nowWall - remoteLastSeen) > STALE_PEER_CLEANUP_MS
                            if (!online || staleByServer || staleByWall) {
                                staleOwnPeerIds.add(doc.id)
                            }
                        }

                        trackedPeers[cid] = TrackedPeer(
                            id = cid,
                            name = name,
                            online = online,
                            voiceActive = voiceActive,
                            remoteLastSeenMs = remoteLastSeen,
                            localFreshUntilElapsedMs = freshUntilElapsed,
                        )
                    }
                    trackedPeers.keys.retainAll(seenIds)
                    knownPeerIds.retainAll(seenIds)
                }

                if (staleOwnPeerIds.isNotEmpty()) {
                    val peersCol = roomRef.collection("peers")
                    scope.launch {
                        staleOwnPeerIds.take(10).forEach { deadId ->
                            try {
                                peersCol.document(deadId).delete().await()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }

                emitActivePeers(if (initializedPeers) newlyJoined else null)
                initializedPeers = true
            }
    }

    private fun startPeerPruneLoop() {
        prunePeersJob?.cancel()
        prunePeersJob = scope.launch {
            while (isActive && running) {
                delay(PEER_PRUNE_INTERVAL_MS)
                emitActivePeers(null)
            }
        }
    }

    private fun emitActivePeers(newlyJoinedOut: MutableList<String>?) {
        val now = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()
        val active = ArrayList<Peer>()
        active.add(Peer(clientId, safeDisplayName, now, localVoiceActive))

        val freshRemotes = ArrayList<TrackedPeer>()
        synchronized(peerLock) {
            trackedPeers.values.forEach { p ->
                val isFresh = p.online && elapsedNow < p.localFreshUntilElapsedMs
                if (isFresh) {
                    freshRemotes.add(p)
                    if (knownPeerIds.add(p.id)) {
                        newlyJoinedOut?.add(p.id)
                    }
                } else {
                    knownPeerIds.remove(p.id)
                }
            }
        }

        // Always put active-voice & freshest peers first so VoiceCallManager picks the live peer.
        freshRemotes.sortWith(
            compareByDescending<TrackedPeer> { it.voiceActive }
                .thenByDescending { it.remoteLastSeenMs },
        )
        freshRemotes.forEach { p ->
            active.add(Peer(p.id, p.name, p.remoteLastSeenMs.coerceAtLeast(now), p.voiceActive))
        }

        postMain {
            onPeers(active)
            newlyJoinedOut?.forEach { onPeerJoined(it) }
        }
    }

    private fun attachMessagesListener() {
        messagesListener?.remove()
        initialMessagesSnapshotPending = true
        synchronized(seenControlDocIds) { seenControlDocIds.clear() }
        messagesListener = roomRef.collection("messages")
            .orderBy("ts", Query.Direction.DESCENDING)
            .limit(80)
            .addSnapshotListener { snapshot, error ->
                if (!running) return@addSnapshotListener
                if (error != null) {
                    logFirestoreError(error, FirestoreOperationType.LIST, "rooms/$cleanRoomCode/messages")
                    return@addSnapshotListener
                }
                val docs = snapshot?.documents?.asReversed() ?: return@addSnapshotListener
                val isInitialBatch = initialMessagesSnapshotPending
                initialMessagesSnapshotPending = false
                val cutoff = chatClearedAtMs
                val parsed = docs.mapNotNull { doc ->
                    val id = doc.getString("id") ?: doc.id
                    val senderUid = doc.getString("senderUid").orEmpty()
                    val senderCid = doc.getString("senderClientId").orEmpty()
                    val name = doc.getString("name")?.takeIf { it.isNotBlank() } ?: "Friend"
                    val text = doc.getString("text")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val ts = doc.getLong("ts") ?: System.currentTimeMillis()
                    val serverCreatedMs = doc.getTimestamp("createdAt")?.toDate()?.time
                    val effectiveTs = serverCreatedMs ?: ts
                    if (cutoff > 0L && effectiveTs <= cutoff) return@mapNotNull null
                    val isMine = senderCid == clientId || (senderUid.isNotBlank() && senderUid == auth.currentUser?.uid)
                    if (ChatProtocol.isControlMessage(text)) {
                        val isNewControl = synchronized(seenControlDocIds) {
                            if (seenControlDocIds.size > 400) seenControlDocIds.clear()
                            seenControlDocIds.add(id)
                        }
                        if (isNewControl && !doc.metadata.hasPendingWrites()) {
                            ChatProtocol.parseControl(text)?.let { ev ->
                                val skipInitialStale = isInitialBatch && ev is ChatControlEvent.Typing
                                val skipSelfReactionEcho = senderCid == clientId &&
                                    (ev is ChatControlEvent.Reaction || ev is ChatControlEvent.Edit)
                                if (!skipInitialStale && !skipSelfReactionEcho) {
                                    postMain { onControl(ev, senderUid, senderCid, isMine) }
                                }
                            }
                        }
                        return@mapNotNull null
                    }
                    val vn = ChatProtocol.parseVoiceNote(text)
                    ChatMsg(
                        id = id,
                        name = name,
                        text = text,
                        ts = ts,
                        mine = isMine,
                        status = if (isMine) MessageStatus.DELIVERED else MessageStatus.DELIVERED,
                        voiceRemoteUrl = vn?.remoteUrl,
                        voiceDurationSec = vn?.durationSec ?: 0,
                        senderUid = senderUid,
                    )
                }
                if (parsed.isNotEmpty()) {
                    postMain { onChat(parsed) }
                }
            }
    }

    private fun startPresenceLoop(uid: String) {
        presenceJob?.cancel()
        presenceJob = scope.launch {
            var created = false
            var tick = 0
            while (isActive && running) {
                val now = System.currentTimeMillis()
                try {
                    if (!created) {
                        peerWriteMutex.withLock {
                            val writtenVoice = localVoiceActive
                            val payload = hashMapOf<String, Any>(
                                "clientId" to clientId,
                                "uid" to uid,
                                "name" to safeDisplayName,
                                "online" to true,
                                "voiceActive" to writtenVoice,
                                "lastSeenMs" to now,
                                "updatedAt" to FieldValue.serverTimestamp(),
                            )
                            peerRef.set(payload).await()
                            created = true
                            if (localVoiceActive != writtenVoice) {
                                peerRef.update(
                                    mapOf(
                                        "name" to safeDisplayName,
                                        "online" to true,
                                        "voiceActive" to localVoiceActive,
                                        "lastSeenMs" to System.currentTimeMillis(),
                                        "updatedAt" to FieldValue.serverTimestamp(),
                                    ),
                                ).await()
                            }
                        }
                    } else {
                        peerWriteMutex.withLock {
                            peerRef.update(
                                mapOf(
                                    "name" to safeDisplayName,
                                    "online" to true,
                                    "voiceActive" to localVoiceActive,
                                    "lastSeenMs" to now,
                                    "updatedAt" to FieldValue.serverTimestamp(),
                                ),
                            ).await()
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    created = false
                    logFirestoreError(t, FirestoreOperationType.WRITE, "rooms/$cleanRoomCode/peers/$clientId")
                }

                // Update Home-screen live "In room now" badge every ~50s (on join and every 2nd tick)
                if (tick % 2 == 0) {
                    updateInviteLivePresence(active = true, nowMs = ServerClock.nowMs())
                }
                tick++
                delay(PRESENCE_INTERVAL_MS)
            }
        }
    }

    private suspend fun updateInviteLivePresence(active: Boolean, nowMs: Long) {
        val ref = invitePresenceRef ?: return
        val myEmail = auth.currentUser?.email?.trim()?.lowercase().orEmpty()
        if (myEmail.isBlank()) return
        try {
            ref.update(
                mapOf(
                    "activeByEmail" to if (active) myEmail else "",
                    "activeByName" to if (active) safeDisplayName else "",
                    "activeAtMs" to if (active) nowMs else 0L,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Pair invite might not exist or might have been removed; safe to ignore.
        }
    }

    private fun updatePlayback(
        videoId: String,
        playing: Boolean,
        position: Double,
        action: String,
        queue: List<String>? = null,
        writeFirestore: Boolean = true,
    ) {
        if (!running) return
        val safePos = if (position.isFinite() && position >= 0.0) position else 0.0
        val cleanVid = videoId.trim().take(32)
        val cleanQueue = queue?.mapNotNull { it.trim().take(32).takeIf { s -> s.isNotEmpty() } }
            ?.distinct()
            ?.take(MAX_QUEUE_SIZE)

        val seq = nextSeq()
        val trackQueueWrite = writeFirestore && cleanQueue != null && roomReady
        val resolvedVid: String
        synchronized(stateLock) {
            if (cleanVid.isNotBlank()) currentVid = cleanVid
            lastT = safePos
            lastPlaying = playing
            if (cleanQueue != null) {
                lastEmittedQueue = cleanQueue
                lastHandledQueueSeq = maxOf(lastHandledQueueSeq, seq)
                if (trackQueueWrite) inFlightQueueWrites++
            }
            resolvedVid = currentVid
        }

        if (roomReady && action != "init") {
            val fastJson = AgoraDataSyncCodec.encodeCmd(
                action = action,
                videoId = resolvedVid,
                position = safePos,
                playing = playing,
                seq = seq,
                by = clientId,
                queue = cleanQueue,
            )
            onFastPacket(fastJson)
        }

        if (!writeFirestore) return

        if (!roomReady) {
            synchronized(pendingLock) {
                val mergedQueue = cleanQueue ?: pendingPlayback?.queue ?: pendingQueue
                pendingPlayback = PendingPlayback(resolvedVid, playing, safePos, action, mergedQueue)
                if (cleanQueue != null) pendingQueue = null
            }
            return
        }

        scope.launch {
            var failed = false
            try {
                roomWriteMutex.withLock {
                    val payload = hashMapOf<String, Any>(
                        "videoId" to resolvedVid,
                        "playing" to playing,
                        "position" to safePos,
                        "action" to action,
                        "actionSeq" to seq,
                        "actionBy" to clientId,
                        "actionAt" to System.currentTimeMillis(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                    if (cleanQueue != null) {
                        payload["queue"] = cleanQueue
                    }
                    roomRef.update(payload).await()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failed = true
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            } finally {
                if (trackQueueWrite) {
                    var rollbackQueue: List<String>? = null
                    synchronized(stateLock) {
                        inFlightQueueWrites = (inFlightQueueWrites - 1).coerceAtLeast(0)
                        if (failed && inFlightQueueWrites == 0 && lastServerQueue != lastEmittedQueue) {
                            lastEmittedQueue = lastServerQueue
                            rollbackQueue = lastServerQueue
                        }
                    }
                    rollbackQueue?.let { q -> postMain { onQueue(q) } }
                }
            }
        }
    }

    fun sendLoad(videoId: String) {
        updatePlayback(videoId = videoId, playing = true, position = 0.0, action = "load")
    }

    fun sendLoadWithQueue(videoId: String, queue: List<String>, startPosSec: Double = 0.0) {
        updatePlayback(videoId = videoId, playing = true, position = startPosSec.coerceAtLeast(0.0), action = "load", queue = queue)
    }

    fun sendPlay(t: Double) {
        updatePlayback(videoId = currentVid, playing = true, position = t, action = "play")
    }

    fun sendPause(t: Double) {
        updatePlayback(videoId = currentVid, playing = false, position = t, action = "pause")
    }

    fun sendSeek(t: Double) {
        updatePlayback(videoId = currentVid, playing = lastPlaying, position = t, action = "seek")
    }

    fun sendPreviousWithQueue(videoId: String, queue: List<String>) {
        updatePlayback(videoId = videoId, playing = true, position = 0.0, action = "prev", queue = queue)
    }

    fun sendNextWithQueue(videoId: String, queue: List<String>, startPosSec: Double = 0.0) {
        updatePlayback(
            videoId = videoId,
            playing = true,
            position = startPosSec.coerceAtLeast(0.0),
            action = "next",
            queue = queue,
        )
    }

    fun sendState(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        lastSyncWriteAt = System.currentTimeMillis()
        updatePlayback(videoId = videoId, playing = playing, position = t, action = "sync")
    }

    fun sendSync(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        val now = System.currentTimeMillis()
        val allowFirestore = now - lastSyncWriteAt >= SYNC_THROTTLE_MS
        if (allowFirestore) lastSyncWriteAt = now
        updatePlayback(
            videoId = videoId,
            playing = playing,
            position = t,
            action = "sync",
            writeFirestore = allowFirestore,
        )
    }

    fun sendQueue(videoIds: List<String>) {
        if (!running) return
        val clean = videoIds.mapNotNull { it.trim().take(32).takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .take(MAX_QUEUE_SIZE)
        val seq = nextSeq()
        val readyNow = roomReady
        synchronized(stateLock) {
            lastEmittedQueue = clean
            lastHandledQueueSeq = maxOf(lastHandledQueueSeq, seq)
            if (readyNow) inFlightQueueWrites++
        }
        if (readyNow) {
            AgoraDataSyncCodec.encodeQueue(clean, seq, clientId)?.let { onFastPacket(it) }
        }
        if (!readyNow) {
            synchronized(pendingLock) { pendingQueue = clean }
            return
        }
        scope.launch {
            var failed = false
            try {
                roomWriteMutex.withLock {
                    roomRef.update(
                        mapOf(
                            "queue" to clean,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failed = true
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            } finally {
                var rollbackQueue: List<String>? = null
                synchronized(stateLock) {
                    inFlightQueueWrites = (inFlightQueueWrites - 1).coerceAtLeast(0)
                    if (failed && inFlightQueueWrites == 0 && lastServerQueue != lastEmittedQueue) {
                        lastEmittedQueue = lastServerQueue
                        rollbackQueue = lastServerQueue
                    }
                }
                rollbackQueue?.let { q -> postMain { onQueue(q) } }
            }
        }
    }

    fun sendReaction(emoji: String) {
        val cleanEmoji = emoji.trim().take(16)
        if (cleanEmoji.isBlank() || !running || !roomReady) return
        val now = System.currentTimeMillis()
        val rid = "r-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        synchronized(stateLock) {
            lastHandledReactionId = rid
            recordBoundedKey(handledFastReactionIds, rid)
        }
        onFastPacket(AgoraDataSyncCodec.encodeReaction(rid, cleanEmoji, safeDisplayName, clientId))
        val local = ReactionEvent(id = rid, emoji = cleanEmoji, name = safeDisplayName, mine = true, ts = now)
        postMain { onReaction(local) }

        scope.launch {
            try {
                roomRef.update(
                    mapOf(
                        "lastReactionId" to rid,
                        "lastReactionEmoji" to cleanEmoji,
                        "lastReactionName" to safeDisplayName,
                        "lastReactionBy" to clientId,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    fun sendMusicVolume(volume: Float) {
        val clamped = ((volume.coerceIn(0f, 1f) * 100f).toInt() / 100.0).coerceIn(0.0, 1.0)
        if (!running) return
        if (!roomReady) {
            synchronized(pendingLock) { pendingVolume = clamped.toFloat() }
            return
        }
        val seq = nextSeq()
        synchronized(stateLock) {
            lastHandledVolumeSeq = maxOf(lastHandledVolumeSeq, seq)
            lastHandledLiveVolumeSeq = maxOf(lastHandledLiveVolumeSeq, seq)
        }
        onFastPacket(AgoraDataSyncCodec.encodeVolume(clamped.toFloat(), finalWrite = true, seq = seq, by = clientId))
        scope.launch {
            try {
                roomWriteMutex.withLock {
                    roomRef.update(
                        mapOf(
                            "musicVolume" to clamped,
                            "volumeSeq" to seq,
                            "volumeBy" to clientId,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    fun sendCrossfade(mode: Int, seconds: Int, style: Int = DjMixStyle.BASS_SWAP) {
        val clampedMode = CrossfadeMode.coerce(mode)
        val clampedSec = CrossfadeMode.clampSeconds(seconds)
        val clampedStyle = DjMixStyle.coerce(style)
        if (!running) return
        if (!roomReady) {
            synchronized(pendingLock) { pendingCrossfade = Triple(clampedMode, clampedSec, clampedStyle) }
            return
        }
        val seq = nextSeq()
        synchronized(stateLock) {
            lastHandledCrossfadeSeq = maxOf(lastHandledCrossfadeSeq, seq)
        }
        onFastPacket(AgoraDataSyncCodec.encodeCrossfade(clampedMode, clampedSec, clampedStyle, seq, clientId))
        scope.launch {
            try {
                roomWriteMutex.withLock {
                    roomRef.update(
                        mapOf(
                            "crossfadeMode" to clampedMode,
                            "crossfadeSeconds" to clampedSec,
                            "crossfadeStyle" to clampedStyle,
                            "crossfadeSeq" to seq,
                            "crossfadeBy" to clientId,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    fun sendAudioPrefs(autoDuck: Boolean, volumeNorm: Boolean, bluetoothMic: Boolean) {
        if (!running) return
        if (!roomReady) {
            synchronized(pendingLock) { pendingAudioPrefs = Triple(autoDuck, volumeNorm, bluetoothMic) }
            return
        }
        val seq = nextSeq()
        synchronized(stateLock) {
            lastHandledAudioPrefsSeq = maxOf(lastHandledAudioPrefsSeq, seq)
        }
        onFastPacket(AgoraDataSyncCodec.encodeAudioPrefs(autoDuck, volumeNorm, bluetoothMic, seq, clientId))
        scope.launch {
            try {
                roomWriteMutex.withLock {
                    roomRef.update(
                        mapOf(
                            "autoDuckEnabled" to autoDuck,
                            "volumeNormalizationEnabled" to volumeNorm,
                            "bluetoothMicEnabled" to bluetoothMic,
                            "audioPrefsSeq" to seq,
                            "audioPrefsBy" to clientId,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    /**
     * Applies an ultra-low-latency Agora DataStream packet on the receiver while deduplicating
     * against the slower authoritative Firestore snapshot carrying the same `seq` or `id`.
     */
    fun applyRemoteFastPacket(packet: AgoraDataPacket) {
        if (!running) return
        val now = System.currentTimeMillis()
        when (packet) {
            is AgoraDataPacket.Cmd -> {
                if (packet.by == clientId || packet.action == "init") return
                bumpSeqAbove(packet.seq)
                val actionKey = "${packet.seq}:${packet.by}:${packet.action}"
                val transitSec = if (packet.playing || packet.action == "load") {
                    (oneWayLatencyMs().coerceIn(0, 400) / 1000.0)
                } else {
                    0.0
                }
                val adjT = (packet.position + transitSec).coerceAtLeast(0.0)
                var queueToEmit: List<String>? = null
                var cmdToEmit: PlayerCmd? = null
                synchronized(stateLock) {
                    if (actionKey == lastHandledActionKey || actionKey in handledFastActionKeys) {
                        return
                    }
                    val prevPeerSeq = lastFastCmdSeqByPeer[packet.by] ?: 0L
                    if (packet.seq < prevPeerSeq) return
                    lastFastCmdSeqByPeer[packet.by] = packet.seq
                    lastHandledActionKey = actionKey
                    recordBoundedKey(handledFastActionKeys, actionKey)
                    if (packet.videoId.isNotBlank()) currentVid = packet.videoId
                    lastPlaying = packet.playing
                    lastT = adjT
                    if (packet.queue != null && packet.seq > lastHandledQueueSeq) {
                        lastHandledQueueSeq = packet.seq
                        lastFastQueueGraceUntilMs = SystemClock.elapsedRealtime() + 2_500L
                        if (packet.queue != lastEmittedQueue) {
                            lastEmittedQueue = packet.queue
                            queueToEmit = packet.queue
                        }
                    }
                    cmdToEmit = when (packet.action) {
                        "load" -> if (packet.videoId.isNotBlank()) PlayerCmd.Load(packet.videoId, packet.by, t = adjT) else null
                        "play" -> PlayerCmd.Play(adjT, now, packet.by)
                        "pause" -> PlayerCmd.Pause(packet.position, now, packet.by)
                        "seek" -> PlayerCmd.Seek(packet.position, now, packet.by)
                        "prev" -> if (packet.videoId.isNotBlank()) PlayerCmd.Previous(packet.videoId, packet.by) else null
                        "next" -> if (packet.videoId.isNotBlank()) PlayerCmd.Next(packet.videoId, packet.by, t = packet.position.coerceAtLeast(0.0)) else null
                        "sync" -> if (packet.videoId.isNotBlank()) PlayerCmd.Sync(packet.videoId, adjT, packet.playing, now, packet.by) else null
                        else -> null
                    }
                }
                queueToEmit?.let { q -> postMain { onQueue(q) } }
                cmdToEmit?.let { cmd -> postMain { onPlayer(cmd) } }
            }

            is AgoraDataPacket.Queue -> {
                if (packet.by == clientId) return
                bumpSeqAbove(packet.seq)
                var emit: List<String>? = null
                synchronized(stateLock) {
                    if (packet.seq <= lastHandledQueueSeq) return
                    lastHandledQueueSeq = packet.seq
                    lastFastQueueGraceUntilMs = SystemClock.elapsedRealtime() + 2_500L
                    if (packet.queue != lastEmittedQueue) {
                        lastEmittedQueue = packet.queue
                        emit = packet.queue
                    }
                }
                emit?.let { q -> postMain { onQueue(q) } }
            }

            is AgoraDataPacket.Volume -> {
                if (packet.by == clientId) return
                bumpSeqAbove(packet.seq)
                synchronized(stateLock) {
                    if (packet.finalWrite) {
                        if (packet.seq <= lastHandledVolumeSeq) return
                        lastHandledVolumeSeq = packet.seq
                        lastHandledLiveVolumeSeq = maxOf(lastHandledLiveVolumeSeq, packet.seq)
                    } else {
                        if (packet.seq <= lastHandledLiveVolumeSeq || packet.seq <= lastHandledVolumeSeq) return
                        lastHandledLiveVolumeSeq = packet.seq
                    }
                }
                postMain { onMusicVolume(packet.volume) }
            }

            is AgoraDataPacket.Crossfade -> {
                if (packet.by == clientId) return
                bumpSeqAbove(packet.seq)
                synchronized(stateLock) {
                    if (packet.seq <= lastHandledCrossfadeSeq) return
                    lastHandledCrossfadeSeq = packet.seq
                }
                postMain { onCrossfade(packet.mode, packet.seconds, packet.style) }
            }

            is AgoraDataPacket.AudioPrefs -> {
                if (packet.by == clientId) return
                bumpSeqAbove(packet.seq)
                synchronized(stateLock) {
                    if (packet.seq <= lastHandledAudioPrefsSeq) return
                    lastHandledAudioPrefsSeq = packet.seq
                }
                postMain { onAudioPrefs(packet.autoDuck, packet.volumeNorm, packet.bluetoothMic) }
            }

            is AgoraDataPacket.Reaction -> {
                if (packet.by == clientId) return
                synchronized(stateLock) {
                    if (packet.id == lastHandledReactionId || packet.id in handledFastReactionIds) return
                    lastHandledReactionId = packet.id
                    recordBoundedKey(handledFastReactionIds, packet.id)
                }
                val ev = ReactionEvent(
                    id = packet.id,
                    emoji = packet.emoji,
                    name = packet.name,
                    mine = false,
                    ts = now,
                )
                postMain { onReaction(ev) }
            }

            else -> Unit
        }
    }

    fun sendChat(text: String) {
        val cleanText = text.trim().take(MAX_MSG_LEN)
        val uid = auth.currentUser?.uid
        if (cleanText.isBlank() || uid.isNullOrBlank() || !running) return

        val now = System.currentTimeMillis()
        val msgId = "m-${now}-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        val local = ChatMsg(
            id = msgId,
            name = safeDisplayName,
            text = cleanText,
            ts = now,
            mine = true,
            status = MessageStatus.SENDING,
            senderUid = uid,
        )
        postMain { onChat(listOf(local)) }

        if (!roomReady) {
            synchronized(pendingLock) {
                if (pendingChats.size < 20) pendingChats.addLast(PendingChat(msgId, cleanText, now))
            }
            scope.launch {
                try {
                    val ctx = firestore.app.applicationContext
                    com.watchparty.app.core.db.WatchPartyDb.get(ctx).enqueueOutbox(
                        roomCode = cleanRoomCode,
                        msgId = msgId,
                        kind = com.watchparty.app.core.sync.OutboxSyncWorker.KIND_CHAT_TEXT,
                        payload = cleanText,
                        createdAtMs = now,
                    )
                    com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(ctx)
                } catch (_: Throwable) {
                }
            }
            return
        }

        deliverChat(msgId, cleanText, now, uid)
    }

    private fun deliverChat(msgId: String, cleanText: String, now: Long, uid: String) {
        if (!running) return
        scope.launch {
            val ctx = firestore.app.applicationContext
            try {
                val payload = hashMapOf<String, Any>(
                    "id" to msgId,
                    "senderUid" to uid,
                    "senderClientId" to clientId,
                    "name" to safeDisplayName,
                    "text" to cleanText,
                    "ts" to now,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                roomRef.collection("messages").document(msgId).set(payload).await()
                try {
                    com.watchparty.app.core.db.WatchPartyDb.get(ctx).deleteOutboxItemByMsgId(cleanRoomCode, msgId)
                } catch (_: Throwable) {
                }
                postMain { onMessageAcked(msgId, MessageStatus.DELIVERED) }
            } catch (t: Throwable) {
                try {
                    com.watchparty.app.core.db.WatchPartyDb.get(ctx).enqueueOutbox(
                        roomCode = cleanRoomCode,
                        msgId = msgId,
                        kind = com.watchparty.app.core.sync.OutboxSyncWorker.KIND_CHAT_TEXT,
                        payload = cleanText,
                        createdAtMs = now,
                    )
                    com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(ctx)
                } catch (_: Throwable) {
                }
                postMain { onMessageAcked(msgId, MessageStatus.SENDING) }
                logFirestoreError(t, FirestoreOperationType.CREATE, "rooms/$cleanRoomCode/messages/$msgId")
            }
        }
    }

    fun sendVoiceNote(durationSec: Int, label: String, localPath: String) {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank() || !running) return
        val safeSec = durationSec.coerceIn(1, 3600)
        val initialWireText = ChatProtocol.encodeVoiceNote(safeSec, label)
        val now = System.currentTimeMillis()
        val msgId = "v-${now}-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        val local = ChatMsg(
            id = msgId,
            name = safeDisplayName,
            text = initialWireText,
            ts = now,
            mine = true,
            status = MessageStatus.SENDING,
            voiceLocalPath = localPath,
            voiceDurationSec = safeSec,
            senderUid = uid,
        )
        postMain { onChat(listOf(local)) }

        if (!roomReady) {
            synchronized(pendingLock) {
                if (pendingVoiceNotes.size < 10) {
                    pendingVoiceNotes.addLast(PendingVoiceNote(msgId, safeSec, label, localPath, now))
                }
            }
            scope.launch {
                try {
                    val ctx = firestore.app.applicationContext
                    com.watchparty.app.core.db.WatchPartyDb.get(ctx).enqueueOutbox(
                        roomCode = cleanRoomCode,
                        msgId = msgId,
                        kind = com.watchparty.app.core.sync.OutboxSyncWorker.KIND_VOICE_NOTE,
                        payload = initialWireText,
                        localFilePath = localPath,
                        durationSec = safeSec,
                        createdAtMs = now,
                    )
                    com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(ctx)
                } catch (_: Throwable) {
                }
            }
            return
        }

        deliverVoiceNote(msgId, safeSec, label, localPath, now, uid)
    }

    private fun deliverVoiceNote(
        msgId: String,
        safeSec: Int,
        label: String,
        localPath: String,
        now: Long,
        uid: String,
    ) {
        if (!running) return
        val initialWireText = ChatProtocol.encodeVoiceNote(safeSec, label)
        scope.launch {
            val ctx = firestore.app.applicationContext
            try {
                val remoteUrl = com.watchparty.app.core.voice.VoiceNoteCloudSync
                    .uploadVoiceNote(ctx, cleanRoomCode, msgId, localPath)
                if (remoteUrl != null) {
                    try {
                        com.watchparty.app.core.db.WatchPartyDb.get(ctx)
                            .setMessageRemoteVoiceUrl(cleanRoomCode, msgId, remoteUrl)
                    } catch (_: Throwable) {
                    }
                }
                val finalWireText = ChatProtocol.encodeVoiceNote(safeSec, label, remoteUrl)
                val payload = hashMapOf<String, Any>(
                    "id" to msgId,
                    "senderUid" to uid,
                    "senderClientId" to clientId,
                    "name" to safeDisplayName,
                    "text" to finalWireText,
                    "ts" to now,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                roomRef.collection("messages").document(msgId).set(payload).await()
                try {
                    com.watchparty.app.core.db.WatchPartyDb.get(ctx).deleteOutboxItemByMsgId(cleanRoomCode, msgId)
                } catch (_: Throwable) {
                }
                postMain { onMessageAcked(msgId, MessageStatus.DELIVERED) }
            } catch (t: Throwable) {
                try {
                    com.watchparty.app.core.db.WatchPartyDb.get(ctx).enqueueOutbox(
                        roomCode = cleanRoomCode,
                        msgId = msgId,
                        kind = com.watchparty.app.core.sync.OutboxSyncWorker.KIND_VOICE_NOTE,
                        payload = initialWireText,
                        localFilePath = localPath,
                        durationSec = safeSec,
                        createdAtMs = now,
                    )
                    com.watchparty.app.core.sync.OutboxSyncWorker.enqueue(ctx)
                } catch (_: Throwable) {
                }
                postMain { onMessageAcked(msgId, MessageStatus.SENDING) }
                logFirestoreError(t, FirestoreOperationType.CREATE, "rooms/$cleanRoomCode/messages/$msgId")
            }
        }
    }

    fun sendControlMessage(encodedControl: String) {
        val cleanText = encodedControl.trim().take(MAX_MSG_LEN)
        val uid = auth.currentUser?.uid
        if (cleanText.isBlank() || uid.isNullOrBlank() || !running || !roomReady) return
        val now = System.currentTimeMillis()
        val msgId = "c-${now}-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        scope.launch {
            try {
                val payload = hashMapOf<String, Any>(
                    "id" to msgId,
                    "senderUid" to uid,
                    "senderClientId" to clientId,
                    "name" to safeDisplayName,
                    "text" to cleanText,
                    "ts" to now,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                roomRef.collection("messages").document(msgId).set(payload).await()
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.CREATE, "rooms/$cleanRoomCode/messages/$msgId")
            }
        }
    }

    fun clearChat() {
        if (!running || !roomReady) return
        val now = serverNowMs()
        chatClearedAtMs = now
        postMain { onChatCleared(now) }
        scope.launch {
            try {
                roomWriteMutex.withLock {
                    roomRef.update(
                        mapOf(
                            "chatClearedAt" to now,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    fun setVoiceActive(active: Boolean, force: Boolean = false) {
        if (!force && localVoiceActive == active) return
        localVoiceActive = active
        emitActivePeers(null)
        if (!running || !roomReady) return
        val uid = auth.currentUser?.uid
        val now = System.currentTimeMillis()
        scope.launch {
            peerWriteMutex.withLock {
                try {
                    peerRef.update(
                        mapOf(
                            "voiceActive" to active,
                            "lastSeenMs" to now,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                } catch (_: Throwable) {
                    if (!uid.isNullOrBlank()) {
                        try {
                            peerRef.set(
                                hashMapOf<String, Any>(
                                    "clientId" to clientId,
                                    "uid" to uid,
                                    "name" to safeDisplayName,
                                    "online" to true,
                                    "voiceActive" to active,
                                    "lastSeenMs" to now,
                                    "updatedAt" to FieldValue.serverTimestamp(),
                                ),
                            ).await()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
    }

    fun refresh() {
        if (!running) return
        if (!roomReady) {
            retryConnect()
            return
        }
        val uid = auth.currentUser?.uid ?: return
        val now = System.currentTimeMillis()
        scope.launch {
            peerWriteMutex.withLock {
                if (!running || !roomReady) return@withLock
                try {
                    peerRef.update(
                        mapOf(
                            "name" to safeDisplayName,
                            "online" to true,
                            "voiceActive" to localVoiceActive,
                            "lastSeenMs" to now,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                } catch (_: Throwable) {
                    try {
                        peerRef.set(
                            hashMapOf<String, Any>(
                                "clientId" to clientId,
                                "uid" to uid,
                                "name" to safeDisplayName,
                                "online" to true,
                                "voiceActive" to localVoiceActive,
                                "lastSeenMs" to now,
                                "updatedAt" to FieldValue.serverTimestamp(),
                            ),
                        ).await()
                    } catch (_: Throwable) {
                    }
                }
            }
            updateInviteLivePresence(active = true, nowMs = now)
        }
    }

    fun stop(onCleanupDone: (() -> Unit)? = null) {
        if (!running) {
            onCleanupDone?.invoke()
            return
        }
        running = false
        roomReady = false
        localVoiceActive = false
        connectJob?.cancel(); connectJob = null
        presenceJob?.cancel(); presenceJob = null
        prunePeersJob?.cancel(); prunePeersJob = null
        roomListener?.remove(); roomListener = null
        peersListener?.remove(); peersListener = null
        messagesListener?.remove(); messagesListener = null
        main.removeCallbacksAndMessages(null)

        val ref = peerRef
        val inviteRef = invitePresenceRef
        val myEmail = auth.currentUser?.email?.trim()?.lowercase().orEmpty()
        cleanupScope.launch {
            withTimeoutOrNull(1_500L) {
                try {
                    peerWriteMutex.withLock {
                        ref.delete().await()
                    }
                } catch (_: Throwable) {
                }
                if (inviteRef != null && myEmail.isNotBlank()) {
                    try {
                        val invSnap = inviteRef.get().await()
                        val curActiveBy = invSnap.getString("activeByEmail").orEmpty().trim().lowercase()
                        if (curActiveBy.isBlank() || curActiveBy == myEmail) {
                            inviteRef.update(
                                mapOf(
                                    "activeByEmail" to "",
                                    "activeByName" to "",
                                    "activeAtMs" to 0L,
                                    "updatedAt" to FieldValue.serverTimestamp(),
                                ),
                            ).await()
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            if (onCleanupDone != null) {
                Handler(Looper.getMainLooper()).post(onCleanupDone)
            }
        }
        scope.cancel()
    }

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun logFirestoreError(
        error: Throwable,
        operationType: FirestoreOperationType,
        path: String?,
    ) {
        val user = auth.currentUser
        val providers = JSONArray()
        user?.providerData?.forEach { p ->
            providers.put(
                JSONObject().apply {
                    put("providerId", p.providerId)
                    put("email", p.email)
                },
            )
        }
        val errInfo = JSONObject().apply {
            put("error", error.message ?: error.toString())
            put("operationType", operationType.wire)
            put("path", path)
            put(
                "authInfo",
                JSONObject().apply {
                    put("userId", user?.uid)
                    put("email", user?.email)
                    put("emailVerified", user?.isEmailVerified)
                    put("isAnonymous", user?.isAnonymous)
                    put("tenantId", user?.tenantId)
                    put("providerInfo", providers)
                },
            )
        }
        Log.e(TAG, "Firestore Error: $errInfo")
    }
}
