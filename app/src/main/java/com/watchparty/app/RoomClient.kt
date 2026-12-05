package com.watchparty.app

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class Peer(
    val id: String,
    val name: String,
    val lastSeen: Long,
)

data class ChatMsg(
    val id: String,
    val name: String,
    val text: String,
    val ts: Long,
    val mine: Boolean,
)

data class ReactionEvent(
    val id: String,
    val emoji: String,
    val name: String,
    val mine: Boolean,
    val ts: Long,
)

sealed interface PlayerCmd {
    data class Load(val videoId: String, val by: String) : PlayerCmd
    data class Play(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Pause(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Seek(val t: Double, val ts: Long, val by: String) : PlayerCmd
    data class Previous(val videoId: String, val by: String) : PlayerCmd
    data class Next(val videoId: String, val by: String) : PlayerCmd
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
 * live emoji reactions, online presence, and room chat strictly between verified
 * member emails in `/rooms/{roomCode}`.
 */
class RoomClient(
    private val firestore: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val roomCode: String,
    private val memberEmails: List<String>,
    private val clientId: String,
    private val displayName: String,
    private val onPeers: (List<Peer>) -> Unit,
    private val onChat: (ChatMsg) -> Unit,
    private val onPlayer: (PlayerCmd) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onPeerJoined: (String) -> Unit = {},
    private val onLinks: (Int) -> Unit = {},
    private val onQueue: (List<String>) -> Unit = {},
    private val onReaction: (ReactionEvent) -> Unit = {},
) {
    companion object {
        private const val TAG = "WatchPartyRoomFS"
        private const val PRESENCE_INTERVAL_MS = 25_000L
        private const val PRESENCE_TTL_MS = 70_000L
        private const val SYNC_THROTTLE_MS = 12_000L
        private const val MAX_QUEUE_SIZE = 50
        private const val MAX_MSG_LEN = 500
    }

    private val cleanRoomCode = roomCode.trim().uppercase()
    private val safeDisplayName = displayName.trim().take(48).ifBlank { "Guest" }
    private val roomRef: DocumentReference = firestore.collection("rooms").document(cleanRoomCode)
    private val peerRef: DocumentReference = roomRef.collection("peers").document(clientId)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var roomListener: ListenerRegistration? = null
    private var peersListener: ListenerRegistration? = null
    private var messagesListener: ListenerRegistration? = null
    private var presenceJob: Job? = null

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

    private val seqCounter = AtomicLong(System.currentTimeMillis() * 10L)
    private var initializedRoomSnap = false
    private var lastHandledSeq = -1L
    private var lastHandledReactionId = ""
    private var lastEmittedQueue: List<String> = emptyList()
    private val knownPeerIds = HashSet<String>()

    private fun nextSeq(): Long {
        val nowBase = System.currentTimeMillis() * 10L
        while (true) {
            val prev = seqCounter.get()
            val next = if (nowBase > prev) nowBase else prev + 1L
            if (seqCounter.compareAndSet(prev, next)) return next
        }
    }

    fun start() {
        if (running) return
        running = true
        postMain {
            onStatus("Connecting…")
            onLinks(0)
            onPeers(listOf(Peer(clientId, safeDisplayName, System.currentTimeMillis())))
        }

        scope.launch {
            val uid = auth.currentUser?.uid
            if (uid.isNullOrBlank()) {
                postMain { onStatus("Sign in required") }
                return@launch
            }

            val ok = ensureRoomExists()
            if (!running) return@launch
            if (!ok) {
                postMain {
                    onStatus("Connection error")
                    onLinks(0)
                }
                return@launch
            }

            roomReady = true
            postMain {
                onStatus("Connected")
                onLinks(1)
            }

            attachRoomListener()
            attachPeersListener()
            attachMessagesListener()
            startPresenceLoop(uid)
        }
    }

    private suspend fun ensureRoomExists(): Boolean {
        val normalizedMembers = memberEmails
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .take(2)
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
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
        )

        try {
            roomRef.set(initialPayload).await()
            return true
        } catch (_: Throwable) {
            // Expected if the room document already exists (update rule forbids overwriting createdAt).
            return try {
                val snap = roomRef.get().await()
                snap.exists()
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
                postMain {
                    onStatus("Reconnecting…")
                    onLinks(0)
                }
                return@addSnapshotListener
            }
            if (snap == null || !snap.exists()) return@addSnapshotListener

            postMain {
                onStatus("Connected")
                onLinks(1)
            }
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

        val rawQueue = (snap.get("queue") as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.take(MAX_QUEUE_SIZE)
            ?: emptyList()

        val reactionId = snap.getString("lastReactionId").orEmpty()
        val reactionEmoji = snap.getString("lastReactionEmoji").orEmpty()
        val reactionName = snap.getString("lastReactionName").orEmpty().ifBlank { "Friend" }
        val reactionBy = snap.getString("lastReactionBy").orEmpty()

        if (rawQueue != lastEmittedQueue) {
            lastEmittedQueue = rawQueue
            postMain { onQueue(rawQueue) }
        }

        val now = System.currentTimeMillis()

        if (!initializedRoomSnap) {
            initializedRoomSnap = true
            lastHandledSeq = actionSeq
            lastHandledReactionId = reactionId
            if (videoId.isNotBlank() && actionBy != clientId) {
                currentVid = videoId
                lastPlaying = playing
                val elapsedSec = if (playing) ((now - actionAt).coerceIn(0L, 60_000L) / 1000.0) else 0.0
                val adjT = (pos + elapsedSec).coerceAtLeast(0.0)
                lastT = adjT
                postMain { onPlayer(PlayerCmd.Sync(videoId, adjT, playing, now, actionBy)) }
            }
            return
        }

        if (reactionId.isNotBlank() && reactionId != lastHandledReactionId) {
            lastHandledReactionId = reactionId
            if (reactionBy != clientId && reactionEmoji.isNotBlank()) {
                val ev = ReactionEvent(
                    id = reactionId,
                    emoji = reactionEmoji,
                    name = reactionName,
                    mine = false,
                    ts = now,
                )
                postMain { onReaction(ev) }
            }
        }

        if (actionSeq <= lastHandledSeq) return
        lastHandledSeq = actionSeq
        if (actionBy == clientId || action == "init") return

        if (videoId.isNotBlank()) currentVid = videoId
        lastPlaying = playing
        val elapsedSec = if (playing) ((now - actionAt).coerceIn(0L, 12_000L) / 1000.0) else 0.0
        val adjT = (pos + elapsedSec).coerceAtLeast(0.0)
        lastT = adjT

        val cmd: PlayerCmd? = when (action) {
            "load" -> if (videoId.isNotBlank()) PlayerCmd.Load(videoId, actionBy) else null
            "play" -> PlayerCmd.Play(adjT, now, actionBy)
            "pause" -> PlayerCmd.Pause(pos, now, actionBy)
            "seek" -> PlayerCmd.Seek(pos, now, actionBy)
            "prev" -> if (videoId.isNotBlank()) PlayerCmd.Previous(videoId, actionBy) else null
            "next" -> if (videoId.isNotBlank()) PlayerCmd.Next(videoId, actionBy) else null
            "sync" -> if (videoId.isNotBlank()) PlayerCmd.Sync(videoId, adjT, playing, now, actionBy) else null
            else -> null
        }

        if (cmd != null) {
            postMain { onPlayer(cmd) }
        }
    }

    private fun attachPeersListener() {
        peersListener?.remove()
        peersListener = roomRef.collection("peers")
            .limit(10)
            .addSnapshotListener { snapshot, error ->
                if (!running) return@addSnapshotListener
                if (error != null) {
                    logFirestoreError(error, FirestoreOperationType.LIST, "rooms/$cleanRoomCode/peers")
                    return@addSnapshotListener
                }
                val now = System.currentTimeMillis()
                val active = ArrayList<Peer>()
                var sawSelf = false
                val newlyJoined = ArrayList<String>()

                snapshot?.documents?.forEach { doc ->
                    val cid = doc.getString("clientId") ?: doc.id
                    val online = doc.getBoolean("online") ?: false
                    val lastSeen = doc.getLong("lastSeenMs") ?: 0L
                    val name = doc.getString("name")?.takeIf { it.isNotBlank() } ?: "Friend"

                    if (cid == clientId) {
                        sawSelf = true
                        active.add(Peer(clientId, safeDisplayName, now))
                    } else if (online && (now - lastSeen) < PRESENCE_TTL_MS) {
                        active.add(Peer(cid, name, lastSeen))
                        if (knownPeerIds.add(cid)) {
                            newlyJoined.add(cid)
                        }
                    } else {
                        knownPeerIds.remove(cid)
                    }
                }
                if (!sawSelf) {
                    active.add(0, Peer(clientId, safeDisplayName, now))
                }
                postMain {
                    onPeers(active)
                    newlyJoined.forEach { onPeerJoined(it) }
                }
            }
    }

    private fun attachMessagesListener() {
        messagesListener?.remove()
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
                val parsed = docs.mapNotNull { doc ->
                    val id = doc.getString("id") ?: doc.id
                    val senderCid = doc.getString("senderClientId").orEmpty()
                    val name = doc.getString("name")?.takeIf { it.isNotBlank() } ?: "Friend"
                    val text = doc.getString("text")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val ts = doc.getLong("ts") ?: System.currentTimeMillis()
                    ChatMsg(
                        id = id,
                        name = name,
                        text = text,
                        ts = ts,
                        mine = senderCid == clientId,
                    )
                }
                postMain {
                    parsed.forEach { onChat(it) }
                }
            }
    }

    private fun startPresenceLoop(uid: String) {
        presenceJob?.cancel()
        presenceJob = scope.launch {
            var created = false
            while (isActive && running) {
                val now = System.currentTimeMillis()
                try {
                    if (!created) {
                        val payload = hashMapOf<String, Any>(
                            "clientId" to clientId,
                            "uid" to uid,
                            "name" to safeDisplayName,
                            "online" to true,
                            "lastSeenMs" to now,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        )
                        peerRef.set(payload).await()
                        created = true
                    } else {
                        peerRef.update(
                            mapOf(
                                "name" to safeDisplayName,
                                "online" to true,
                                "lastSeenMs" to now,
                                "updatedAt" to FieldValue.serverTimestamp(),
                            ),
                        ).await()
                    }
                } catch (t: Throwable) {
                    created = false
                    logFirestoreError(t, FirestoreOperationType.WRITE, "rooms/$cleanRoomCode/peers/$clientId")
                }
                delay(PRESENCE_INTERVAL_MS)
            }
        }
    }

    private fun updatePlayback(
        videoId: String,
        playing: Boolean,
        position: Double,
        action: String,
    ) {
        if (!running || !roomReady) return
        val safePos = if (position.isFinite() && position >= 0.0) position else 0.0
        val cleanVid = videoId.trim().take(32)
        if (cleanVid.isNotBlank()) currentVid = cleanVid
        lastT = safePos
        lastPlaying = playing
        val seq = nextSeq()
        lastHandledSeq = seq

        scope.launch {
            try {
                roomRef.update(
                    mapOf(
                        "videoId" to currentVid,
                        "playing" to playing,
                        "position" to safePos,
                        "action" to action,
                        "actionSeq" to seq,
                        "actionBy" to clientId,
                        "actionAt" to System.currentTimeMillis(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    fun sendLoad(videoId: String) {
        updatePlayback(videoId = videoId, playing = true, position = 0.0, action = "load")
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

    fun sendPrevious(videoId: String) {
        updatePlayback(videoId = videoId, playing = true, position = 0.0, action = "prev")
    }

    fun sendNext(videoId: String) {
        updatePlayback(videoId = videoId, playing = true, position = 0.0, action = "next")
    }

    fun sendState(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        lastSyncWriteAt = System.currentTimeMillis()
        updatePlayback(videoId = videoId, playing = playing, position = t, action = "sync")
    }

    fun sendSync(videoId: String, t: Double, playing: Boolean) {
        if (videoId.isBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastSyncWriteAt < SYNC_THROTTLE_MS) return
        lastSyncWriteAt = now
        updatePlayback(videoId = videoId, playing = playing, position = t, action = "sync")
    }

    fun sendQueue(videoIds: List<String>) {
        if (!running || !roomReady) return
        val clean = videoIds.mapNotNull { it.trim().take(32).takeIf { s -> s.isNotEmpty() } }
            .distinct()
            .take(MAX_QUEUE_SIZE)
        lastEmittedQueue = clean
        scope.launch {
            try {
                roomRef.update(
                    mapOf(
                        "queue" to clean,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "rooms/$cleanRoomCode")
            }
        }
    }

    fun sendReaction(emoji: String) {
        val cleanEmoji = emoji.trim().take(16)
        if (cleanEmoji.isBlank() || !running || !roomReady) return
        val now = System.currentTimeMillis()
        val rid = "r-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        lastHandledReactionId = rid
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

    fun sendChat(text: String) {
        val cleanText = text.trim().take(MAX_MSG_LEN)
        val uid = auth.currentUser?.uid
        if (cleanText.isBlank() || uid.isNullOrBlank() || !running || !roomReady) return

        val now = System.currentTimeMillis()
        val msgId = "m-${now}-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        val local = ChatMsg(
            id = msgId,
            name = safeDisplayName,
            text = cleanText,
            ts = now,
            mine = true,
        )
        postMain { onChat(local) }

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

    fun requestState() {
        // Firestore addSnapshotListener is always live; nothing extra to poll.
    }

    fun refresh() {
        if (!running || !roomReady) return
        val uid = auth.currentUser?.uid ?: return
        scope.launch {
            try {
                peerRef.update(
                    mapOf(
                        "name" to safeDisplayName,
                        "online" to true,
                        "lastSeenMs" to System.currentTimeMillis(),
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
                            "lastSeenMs" to System.currentTimeMillis(),
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        roomReady = false
        presenceJob?.cancel()
        presenceJob = null
        roomListener?.remove()
        roomListener = null
        peersListener?.remove()
        peersListener = null
        messagesListener?.remove()
        messagesListener = null

        val ref = peerRef
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ref.delete().await()
            } catch (_: Throwable) {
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
