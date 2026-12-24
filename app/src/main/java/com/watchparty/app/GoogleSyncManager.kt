package com.watchparty.app

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import com.watchparty.app.core.drive.GoogleDriveManager
import com.watchparty.app.core.push.WatchPartyFirebase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class GoogleAccountState(
    val configured: Boolean = false,
    val signedIn: Boolean = false,
    val loading: Boolean = false,
    val uid: String = "",
    val email: String = "",
    val displayName: String = "",
    val selfRoomCode: String = "",
    val error: String? = null,
)

data class SavedFriendPair(
    val id: String,
    val friendEmail: String,
    val friendLabel: String,
    val roomCode: String,
    val friendActiveAtMs: Long = 0L,
)

enum class FirestoreOperationType(val wire: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

/**
 * Calibrates local System.currentTimeMillis() against Firestore server UTC so invites
 * and live friend badges stay accurate even when users' phone clocks differ by minutes or hours.
 */
object ServerClock {
    @Volatile
    var offsetMs: Long = 0L
        private set

    @Volatile
    var calibrated: Boolean = false
        private set

    fun nowMs(): Long = System.currentTimeMillis() + offsetMs

    fun updateFromServerTimestamp(serverMs: Long, rttMs: Long = 0L) {
        if (serverMs <= 0L) return
        val halfRtt = rttMs.coerceIn(0L, 4_000L) / 2L
        offsetMs = (serverMs + halfRtt) - System.currentTimeMillis()
        calibrated = true
    }
}

class GoogleSyncManager(private val appContext: Context) {

    companion object {
        private const val TAG = "WatchPartyGoogleSync"
        private const val ROOM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private const val MAX_EMAIL_LEN = 160
        private const val MAX_LABEL_LEN = 48
        private const val MAX_FRIENDS_QUERY = 25L
        private const val INVITE_TTL_MS = 120_000L
        private const val INVITE_FUTURE_SKEW_TOLERANCE_MS = 30_000L

        fun selfRoomCodeForEmail(email: String): String {
            val normalized = email.trim().lowercase()
            return deriveRoomCode("watchparty:self:$normalized")
        }

        fun pairRoomCodeForEmails(emailA: String, emailB: String): String {
            val sorted = listOf(emailA.trim().lowercase(), emailB.trim().lowercase()).sorted()
            return deriveRoomCode("watchparty:pair:${sorted[0]}|${sorted[1]}")
        }

        private fun deriveRoomCode(seed: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(seed.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(12)
            for (i in 0 until 12) {
                val idx = (digest[i].toInt() and 0xFF) % ROOM_ALPHABET.length
                sb.append(ROOM_ALPHABET[idx])
            }
            return sb.toString()
        }

        suspend fun respondToInviteStandalone(
            context: Context,
            roomCode: String,
            friendEmail: String,
            accepted: Boolean,
            isGroup: Boolean = false,
        ) {
            val appCtx = context.applicationContext
            val cleanCode = roomCode.trim().uppercase()
            if (cleanCode.length != 12) return
            try {
                AppSettingsStore.init(appCtx)
                val firebaseAuth = WatchPartyFirebase.auth(appCtx) ?: return
                val user = firebaseAuth.currentUser ?: return
                val firestore = WatchPartyFirebase.firestore(appCtx) ?: return

                val myEmail = user.email?.trim()?.lowercase().orEmpty()
                if (myEmail.isBlank()) return
                AppSettingsStore.awaitLoaded()
                val myName = AppSettingsStore.getSavedName(appCtx)
                    .ifBlank { user.displayName.orEmpty() }
                    .ifBlank { myEmail.substringBefore("@") }
                    .trim()
                    .take(MAX_LABEL_LEN)
                    .ifBlank { "Friend" }
                val resolvedIsGroup = isGroup || try {
                    com.watchparty.app.core.db.WatchPartyDb.get(appCtx)
                        .loadGroupRooms()
                        .any { it.roomCode.equals(cleanCode, ignoreCase = true) }
                } catch (_: Throwable) {
                    false
                }

                writeInviteResponseAndChatMessage(
                    firestore = firestore,
                    uid = user.uid,
                    myEmail = myEmail,
                    myName = myName,
                    roomCode = cleanCode,
                    friendEmail = friendEmail.trim().lowercase(),
                    accepted = accepted,
                    isGroup = resolvedIsGroup,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Standalone invite response failed", t)
            }
        }

        internal suspend fun writeInviteResponseAndChatMessage(
            firestore: FirebaseFirestore,
            uid: String,
            myEmail: String,
            myName: String,
            roomCode: String,
            friendEmail: String,
            accepted: Boolean,
            isGroup: Boolean = false,
        ) {
            val cleanCode = roomCode.trim().uppercase()
            if (cleanCode.length != 12 || uid.isBlank() || myEmail.isBlank()) return
            val safeName = myName.trim().take(MAX_LABEL_LEN).ifBlank { "Friend" }
            val now = ServerClock.nowMs()
            val status = if (accepted) "joined" else "cancelled"
            val inviteCol = if (isGroup) "groupInvites" else "pairInvites"

            // 1) Update pairInvites/groupInvites status so sender/receiver state stays in sync.
            try {
                firestore.collection(inviteCol)
                    .document(cleanCode)
                    .update(
                        mapOf(
                            "inviteStatus" to status,
                            "inviteResponseByName" to safeName,
                            "inviteResponseAtMs" to now,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "$inviteCol response update failed: ${t.message}")
            }

            // 2) Ensure the room document exists before posting the chat status message.
            val roomRef = firestore.collection("rooms").document(cleanCode)
            val roomSnap = try {
                roomRef.get().await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (roomSnap == null || !roomSnap.exists()) {
                try {
                    val members: List<String> = if (isGroup) {
                        val grpSnap = try {
                            firestore.collection("groupInvites").document(cleanCode).get().await()
                        } catch (_: Throwable) {
                            null
                        }
                        val loaded = (grpSnap?.get("memberEmails") as? List<*>)
                            ?.mapNotNull { (it as? String)?.trim()?.lowercase()?.takeIf { s -> s.isNotBlank() } }
                            .orEmpty()
                        (loaded + listOf(myEmail, friendEmail.trim().lowercase()))
                            .filter { it.isNotBlank() }
                            .distinct()
                            .sorted()
                            .take(12)
                    } else {
                        var resolvedOther = friendEmail.trim().lowercase()
                        if (resolvedOther.isBlank()) {
                            val pairSnap = try {
                                firestore.collection("pairInvites").document(cleanCode).get().await()
                            } catch (_: Throwable) {
                                null
                            }
                            val pairMembers = (pairSnap?.get("memberEmails") as? List<*>)
                                ?.mapNotNull { (it as? String)?.trim()?.lowercase() }
                                .orEmpty()
                            resolvedOther = pairMembers.firstOrNull { it != myEmail }.orEmpty()
                        }
                    if (resolvedOther.isNotBlank() && resolvedOther != myEmail) {
                        listOf(myEmail, resolvedOther).sorted()
                    } else {
                        // Do not permanently create a single-member room doc (memberEmails is immutable in rules).
                        emptyList()
                    }
                    }
                    if (members.size < 2) {
                        throw IllegalStateException("Partner email unresolved; skipping room creation")
                    }
                    val safeClient = "inv-${uid.replace(Regex("[^a-zA-Z0-9_\\-]"), "").take(20).ifBlank { "user" }}"
                    val initRoom = hashMapOf<String, Any>(
                        "roomCode" to cleanCode,
                        "memberEmails" to members,
                        "videoId" to "",
                        "playing" to false,
                        "position" to 0.0,
                        "action" to "init",
                        "actionSeq" to 0L,
                        "actionBy" to safeClient,
                        "actionAt" to now,
                        "queue" to emptyList<String>(),
                        "lastReactionId" to "",
                        "lastReactionEmoji" to "",
                        "lastReactionName" to "",
                        "lastReactionBy" to "",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                    roomRef.set(initRoom).await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Room may have been created concurrently by the inviter; proceed to write message.
                }
            }

            // 3) Post a synced System chat message so both users see Join or Cancel inside room chat.
            val msgId = "inv-${now}-${UUID.randomUUID().toString().replace("-", "").take(8)}"
            val safeClient = "inv-${uid.replace(Regex("[^a-zA-Z0-9_\\-]"), "").take(20).ifBlank { "user" }}"
            val statusText = if (accepted) {
                "$safeName joined the room"
            } else {
                "$safeName declined the invite"
            }
            try {
                val payload = hashMapOf<String, Any>(
                    "id" to msgId,
                    "senderUid" to uid,
                    "senderClientId" to safeClient,
                    "name" to "System",
                    "text" to statusText,
                    "ts" to now,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                roomRef.collection("messages").document(msgId).set(payload).await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to post invite status message to room chat: ${t.message}")
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var auth: FirebaseAuth? = null
    private var db: FirebaseFirestore? = null
    val firebaseAuth: FirebaseAuth? get() = auth
    val firestore: FirebaseFirestore? get() = db
    private var webClientId: String = ""
    private var friendsListener: ListenerRegistration? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null
    private var lastBoundUid: String? = null
    private var lastBoundEmail: String? = null
    private val listenerLock = Any()
    private val authGeneration = AtomicLong(0L)

    private val _account = MutableStateFlow(GoogleAccountState())
    val account: StateFlow<GoogleAccountState> = _account.asStateFlow()

    private val _friends = MutableStateFlow<List<SavedFriendPair>>(emptyList())
    val friends: StateFlow<List<SavedFriendPair>> = _friends.asStateFlow()

    private val _incomingInvite = MutableStateFlow<IncomingRoomInvite?>(null)
    val incomingInvite: StateFlow<IncomingRoomInvite?> = _incomingInvite.asStateFlow()

    @Volatile
    private var activeRoomCode: String? = null

    @Volatile
    var inviteNotificationsEnabled: Boolean = true

    private val handledInviteIds = Collections.synchronizedSet(HashSet<String>())
    private val notifiedInviteIds = Collections.synchronizedSet(HashSet<String>())

    init {
        RoomInviteNotifier.onRemoteInviteCancelled = { roomCode, inviteId ->
            if (inviteId.isNotBlank()) handledInviteIds.add(inviteId)
            val current = _incomingInvite.value
            if (current != null &&
                (current.roomCode == roomCode || (inviteId.isNotBlank() && current.inviteId == inviteId))
            ) {
                _incomingInvite.value = null
            }
        }
        initFirebase()
    }

    fun setActiveRoomCode(roomCode: String?) {
        val clean = roomCode?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        activeRoomCode = clean
        com.watchparty.app.core.keepalive.PresenceService.activeRoomCode = clean
        if (clean != null) {
            RoomInviteNotifier.cancelNotification(appContext, clean)
            val cur = _incomingInvite.value
            if (cur != null && cur.roomCode == clean) {
                handledInviteIds.add(cur.inviteId)
                _incomingInvite.value = null
            }
        }
    }

    private fun resStr(id: Int): String = try {
        appContext.getString(id).trim()
    } catch (_: Throwable) {
        ""
    }

    private fun initFirebase() {
        val resWebClientId = resStr(R.string.wp_google_web_client_id)
        webClientId = if (resWebClientId.isNotBlank()) {
            resWebClientId
        } else {
            val defaultId = appContext.resources.getIdentifier("default_web_client_id", "string", appContext.packageName)
            if (defaultId != 0) resStr(defaultId) else ""
        }

        if (webClientId.isBlank()) {
            _account.value = GoogleAccountState(configured = false)
            return
        }

        try {
            val firebaseAuth = WatchPartyFirebase.auth(appContext)
            val firestore = WatchPartyFirebase.firestore(appContext)
            if (firebaseAuth == null || firestore == null) {
                _account.value = GoogleAccountState(configured = false)
                return
            }

            auth = firebaseAuth
            db = firestore
            _account.value = GoogleAccountState(configured = true)

            testConnection()

            firebaseAuth.pendingAuthResult?.addOnSuccessListener { result ->
                if (result?.user != null) {
                    onAuthChanged(result.user)
                }
            }

            val listener = FirebaseAuth.AuthStateListener { fa ->
                onAuthChanged(fa.currentUser)
            }
            authListener = listener
            firebaseAuth.addAuthStateListener(listener)
        } catch (t: Throwable) {
            Log.e(TAG, "Firebase init failed", t)
            _account.value = GoogleAccountState(
                configured = false,
                error = "Unable to initialize Google Sync.",
            )
        }
    }

    private fun testConnection() {
        val firestore = db ?: return
        scope.launch {
            try {
                firestore.collection("test").document("connection").get(Source.SERVER).await()
            } catch (t: Throwable) {
                val msg = t.message.orEmpty()
                if (msg.contains("the client is offline", ignoreCase = true)) {
                    Log.e(TAG, "Please check your Firebase configuration (client is offline).")
                }
            }
        }
    }

    private fun onAuthChanged(user: FirebaseUser?) {
        if (user == null) {
            GoogleDriveManager.clearSession(sessionExpired = false)
            CrashReporter.setUser(uid = null, signedIn = false)
            authGeneration.incrementAndGet()
            lastBoundUid = null
            lastBoundEmail = null
            detachFriendsListener()
            _friends.value = emptyList()
            _incomingInvite.value?.let { RoomInviteNotifier.cancelNotification(appContext, it.roomCode) }
            _incomingInvite.value = null
            _account.value = GoogleAccountState(configured = true, signedIn = false)
            return
        }

        CrashReporter.setUser(uid = user.uid, signedIn = true)
        val email = user.email?.trim()?.lowercase().orEmpty()
        val display = user.displayName?.trim()?.take(MAX_LABEL_LEN).orEmpty()
            .ifBlank { email.substringBefore("@").take(MAX_LABEL_LEN).ifBlank { "User" } }
        val selfRoom = if (email.isNotBlank()) selfRoomCodeForEmail(email) else ""

        val sameUser = lastBoundUid == user.uid && lastBoundEmail == email && friendsListener != null
        _account.value = GoogleAccountState(
            configured = true,
            signedIn = true,
            loading = false,
            uid = user.uid,
            email = email,
            displayName = display,
            selfRoomCode = selfRoom,
            error = null,
        )
        if (sameUser) return

        val gen = authGeneration.incrementAndGet()
        detachFriendsListener()
        lastBoundUid = user.uid
        lastBoundEmail = email

        if (email.isNotBlank()) {
            com.watchparty.app.core.keepalive.PresenceService.syncAccountNow(appContext)
            scope.launch {
                ensureUserProfile(user.uid, email, display)
                if (authGeneration.get() == gen && auth?.currentUser?.uid == user.uid) {
                    attachFriendsListener(email, gen)
                }
            }
        }
    }

    private fun detachFriendsListener() {
        synchronized(listenerLock) {
            friendsListener?.remove()
            friendsListener = null
        }
    }

    private suspend fun ensureUserProfile(uid: String, email: String, displayName: String) {
        val firestore = db ?: return
        val path = "users/$uid"
        val docRef = firestore.collection("users").document(uid)
        try {
            val tStart = System.currentTimeMillis()
            val snap = docRef.get().await()
            val safeName = displayName.trim().take(MAX_LABEL_LEN).ifBlank { "User" }
            if (!snap.exists()) {
                val payload = hashMapOf<String, Any>(
                    "uid" to uid,
                    "email" to email,
                    "displayName" to safeName,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                docRef.set(payload).await()
            } else {
                docRef.update(
                    mapOf(
                        "displayName" to (snap.getString("displayName").orEmpty().trim().ifBlank { safeName }),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            }
            val serverSnap = docRef.get(Source.SERVER).await()
            val serverMs = serverSnap.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
            val rtt = (System.currentTimeMillis() - tStart).coerceAtLeast(0L)
            ServerClock.updateFromServerTimestamp(serverMs, rtt)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logFirestoreError(t, FirestoreOperationType.WRITE, path)
        }
    }

    private fun attachFriendsListener(myEmail: String, expectedGen: Long) {
        val firestore = db ?: return
        val path = "pairInvites"
        synchronized(listenerLock) {
            if (authGeneration.get() != expectedGen) return
            friendsListener?.remove()
            friendsListener = firestore
                .collection("pairInvites")
                .whereArrayContains("memberEmails", myEmail)
                .limit(MAX_FRIENDS_QUERY)
                .addSnapshotListener { snapshot, error ->
                if (authGeneration.get() != expectedGen) return@addSnapshotListener
            if (error != null) {
                    logFirestoreError(error, FirestoreOperationType.LIST, path)
                    return@addSnapshotListener
                }
                val nowMs = ServerClock.nowMs()
                var freshestInvite: IncomingRoomInvite? = null

                val list = snapshot?.documents?.mapNotNull { doc ->
                    val roomCode = doc.getString("roomCode") ?: return@mapNotNull null
                    val createdByEmail = doc.getString("createdByEmail")?.trim()?.lowercase().orEmpty()
                    val createdByName = doc.getString("createdByName")?.trim().orEmpty()
                    val otherEmail = doc.getString("otherEmail")?.trim()?.lowercase().orEmpty()
                    val activeByEmail = doc.getString("activeByEmail")?.trim()?.lowercase().orEmpty()
                    val activeByName = doc.getString("activeByName")?.trim().orEmpty()
                    val rawActiveAtMs = doc.getLong("activeAtMs") ?: 0L
                    val docUpdatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L

                    val inviteId = doc.getString("inviteId")?.trim().orEmpty()
                    val inviteByEmail = doc.getString("inviteByEmail")?.trim()?.lowercase().orEmpty()
                    val inviteByName = doc.getString("inviteByName")?.trim().orEmpty()
                    val rawInviteAtMs = doc.getLong("inviteAtMs") ?: 0L
                    val inviteStatus = doc.getString("inviteStatus")?.trim().orEmpty()

                    val friendEmail = if (createdByEmail == myEmail) otherEmail else createdByEmail
                    if (friendEmail.isBlank()) return@mapNotNull null

                    val effectiveActiveAtMs = when {
                        rawActiveAtMs <= 0L -> 0L
                        ServerClock.calibrated && docUpdatedAtMs > 0L && (nowMs - docUpdatedAtMs) > 120_000L -> 0L
                        else -> rawActiveAtMs
                    }
                    val friendIsActive = activeByEmail == friendEmail && effectiveActiveAtMs > 0L
                    val baseLabel = if (createdByEmail == myEmail) {
                        friendEmail.substringBefore("@")
                    } else {
                        createdByName.ifBlank { friendEmail.substringBefore("@") }
                    }
                    val label = if (friendIsActive && activeByName.isNotBlank()) activeByName else baseLabel

                    val inviteAgeMs = nowMs - rawInviteAtMs
                    val inviteNotStaleByServerDoc = !ServerClock.calibrated || docUpdatedAtMs <= 0L ||
                        (nowMs - docUpdatedAtMs) <= 180_000L
                    val inviteTimeFresh = rawInviteAtMs > 0L &&
                        inviteAgeMs in -INVITE_FUTURE_SKEW_TOLERANCE_MS..INVITE_TTL_MS &&
                        inviteNotStaleByServerDoc

                    val isFreshRing = inviteNotificationsEnabled &&
                        inviteStatus == "ringing" &&
                        inviteId.isNotBlank() &&
                        inviteByEmail == friendEmail &&
                        inviteTimeFresh &&
                        !handledInviteIds.contains(inviteId) &&
                        activeRoomCode != roomCode
                    if (isFreshRing) {
                        val candidate = IncomingRoomInvite(
                            inviteId = inviteId,
                            roomCode = roomCode,
                            fromEmail = friendEmail,
                            fromName = inviteByName.ifBlank { label },
                            inviteAtMs = rawInviteAtMs,
                        )
                        if (freshestInvite == null || candidate.inviteAtMs > freshestInvite!!.inviteAtMs) {
                            freshestInvite = candidate
                        }
                    }

                    SavedFriendPair(
                        id = doc.id,
                        friendEmail = friendEmail,
                        friendLabel = label,
                        roomCode = roomCode,
                        friendActiveAtMs = if (friendIsActive) effectiveActiveAtMs else 0L,
                    )
                }?.sortedWith(
                    compareByDescending<SavedFriendPair> { it.friendActiveAtMs }
                        .thenBy { it.friendLabel.lowercase() },
                ) ?: emptyList()
                _friends.value = list

                val prevInvite = _incomingInvite.value
                _incomingInvite.value = freshestInvite
                val activeInvite = freshestInvite
                if (activeInvite != null) {
                    if (notifiedInviteIds.add(activeInvite.inviteId)) {
                        if (notifiedInviteIds.size > 100) {
                            notifiedInviteIds.clear()
                            notifiedInviteIds.add(activeInvite.inviteId)
                        }
                        if (RoomInviteNotifier.claimInviteNotification(activeInvite.roomCode, activeInvite.inviteId)) {
                            RoomInviteNotifier.showIncomingInviteNotification(appContext, activeInvite)
                        }
                    }
                } else if (prevInvite != null) {
                    RoomInviteNotifier.releaseInviteNotification(prevInvite.roomCode, prevInvite.inviteId)
                    RoomInviteNotifier.cancelNotification(appContext, prevInvite.roomCode)
                }
            }
        }
    }

    fun sendRoomInvite(roomCode: String, myName: String) {
        if (!inviteNotificationsEnabled) return
        val acc = _account.value
        val firestore = db ?: return
        val cleanCode = roomCode.trim().uppercase()
        if (!acc.signedIn || acc.email.isBlank() || cleanCode.length != 12) return
        val safeName = myName.trim()
            .ifBlank { acc.displayName }
            .ifBlank { acc.email.substringBefore("@") }
            .take(MAX_LABEL_LEN)
            .ifBlank { "Friend" }
        val now = ServerClock.nowMs()
        val inviteId = "inv-${now}-${UUID.randomUUID().toString().replace("-", "").take(8)}"
        scope.launch {
            try {
                firestore.collection("pairInvites")
                    .document(cleanCode)
                    .update(
                        mapOf(
                            "inviteId" to inviteId,
                            "inviteByEmail" to acc.email,
                            "inviteByName" to safeName,
                            "inviteAtMs" to now,
                            "inviteStatus" to "ringing",
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.UPDATE, "pairInvites/$cleanCode")
            }
        }
    }

    fun respondToRoomInvite(
        roomCode: String,
        friendEmail: String,
        inviteId: String,
        myName: String,
        accepted: Boolean,
        isGroup: Boolean = false,
    ) {
        val cleanCode = roomCode.trim().uppercase()
        if (inviteId.isNotBlank()) handledInviteIds.add(inviteId)
        val cur = _incomingInvite.value
        if (cur != null && (cur.roomCode == cleanCode || (inviteId.isNotBlank() && cur.inviteId == inviteId))) {
            _incomingInvite.value = null
        }
        RoomInviteNotifier.cancelNotification(appContext, cleanCode)

        val acc = _account.value
        val firestore = db ?: return
        if (!acc.signedIn || acc.uid.isBlank() || acc.email.isBlank() || cleanCode.length != 12) return
        val safeName = myName.trim()
            .ifBlank { acc.displayName }
            .ifBlank { acc.email.substringBefore("@") }
            .take(MAX_LABEL_LEN)
            .ifBlank { "Friend" }

        scope.launch {
            writeInviteResponseAndChatMessage(
                firestore = firestore,
                uid = acc.uid,
                myEmail = acc.email,
                myName = safeName,
                roomCode = cleanCode,
                friendEmail = friendEmail.trim().lowercase(),
                accepted = accepted,
                isGroup = isGroup,
            )
        }
    }

    fun updateProfileDisplayName(newName: String) {
        val acc = _account.value
        val firestore = db ?: return
        val safe = newName.trim().take(MAX_LABEL_LEN)
        if (!acc.signedIn || acc.uid.isBlank() || safe.isBlank()) return
        scope.launch {
            try {
                firestore.collection("users")
                    .document(acc.uid)
                    .update(
                        mapOf(
                            "displayName" to safe,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
            } catch (_: Throwable) {
            }
        }
    }

    fun signInWithGoogle(activity: Activity, onSuccessName: (String) -> Unit = {}) {
        val firebaseAuth = auth
        if (firebaseAuth == null || webClientId.isBlank()) {
            _account.value = _account.value.copy(
                error = "Google Sign-In is not configured yet.",
            )
            return
        }

        _account.update { it.copy(loading = true, error = null) }

        scope.launch {
            try {
                val result = try {
                    val credentialManager = CredentialManager.create(activity)
                    val idToken = requestGoogleIdToken(activity, credentialManager)
                    val cred = GoogleAuthProvider.getCredential(idToken, null)
                    firebaseAuth.signInWithCredential(cred).await()
                } catch (cancel: GetCredentialCancellationException) {
                    throw cancel
                } catch (credErr: Throwable) {
                    val msg = credErr.message.orEmpty()
                    if (msg.contains("canceled", ignoreCase = true) || msg.contains("cancelled", ignoreCase = true)) {
                        throw credErr
                    }
                    Log.w(TAG, "CredentialManager failed (${credErr.javaClass.simpleName}: $msg), falling back to browser OAuth")
                    signInViaFirebaseOAuthProvider(activity, firebaseAuth)
                }

                val signedName = result.user?.displayName?.trim().orEmpty()
                if (signedName.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        onSuccessName(signedName.take(24))
                    }
                }
                _account.update { it.copy(loading = false, error = null) }
            } catch (_: GetCredentialCancellationException) {
                _account.update { it.copy(loading = false, error = null) }
            } catch (t: Throwable) {
                Log.e(TAG, "Google sign-in failed", t)
                val msg = t.message.orEmpty()
                if (msg.contains("canceled", ignoreCase = true) || msg.contains("cancelled", ignoreCase = true)) {
                    _account.update { it.copy(loading = false, error = null) }
                } else {
                    _account.update {
                        it.copy(
                            loading = false,
                            error = "Google sign-in failed: ${msg.take(120).ifBlank { "please try again" }}",
                        )
                    }
                }
            }
        }
    }

    private suspend fun signInViaFirebaseOAuthProvider(
        activity: Activity,
        firebaseAuth: FirebaseAuth,
    ) = withContext(Dispatchers.Main) {
        val provider = OAuthProvider.newBuilder("google.com", firebaseAuth)
            .addCustomParameter("prompt", "select_account")
            .build()
        firebaseAuth.startActivityForSignInWithProvider(activity, provider).await()
    }

    private suspend fun requestGoogleIdToken(
        activity: Activity,
        credentialManager: CredentialManager,
    ): String {
        val signInOption = GetSignInWithGoogleOption.Builder(webClientId).build()
        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        val response = try {
            credentialManager.getCredential(activity, primaryRequest)
        } catch (primaryErr: GetCredentialException) {
            if (primaryErr is GetCredentialCancellationException) throw primaryErr
            val fallbackOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webClientId)
                .setAutoSelectEnabled(false)
                .build()
            val fallbackRequest = GetCredentialRequest.Builder()
                .addCredentialOption(fallbackOption)
                .build()
            credentialManager.getCredential(activity, fallbackRequest)
        }

        val credential = response.credential
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            val tokenCred = GoogleIdTokenCredential.createFrom(credential.data)
            return tokenCred.idToken
        }
        throw IllegalStateException("Google ID token was not returned.")
    }

    fun signOut(activity: Activity? = null) {
        authGeneration.incrementAndGet()
        lastBoundUid = null
        lastBoundEmail = null
        detachFriendsListener()
        auth?.signOut()
        GoogleDriveManager.clearSession(sessionExpired = false)
        _friends.value = emptyList()
        _incomingInvite.value?.let { RoomInviteNotifier.cancelNotification(appContext, it.roomCode) }
        _incomingInvite.value = null
        _account.value = GoogleAccountState(configured = auth != null, signedIn = false)
        if (activity != null) {
            scope.launch {
                try {
                    CredentialManager.create(activity)
                        .clearCredentialState(ClearCredentialStateRequest())
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun addFriend(friendEmailRaw: String, friendLabelRaw: String = "", onDone: (String?) -> Unit = {}) {
        val acc = _account.value
        val firestore = db
        if (!acc.signedIn || acc.uid.isBlank() || acc.email.isBlank() || firestore == null) {
            onDone("Please sign in with Google first.")
            return
        }

        val cleanEmail = friendEmailRaw.trim().lowercase()
        if (cleanEmail.length < 5 || cleanEmail.length > MAX_EMAIL_LEN || !EMAIL_REGEX.matches(cleanEmail)) {
            onDone("Enter a valid Google email address (e.g. friend@gmail.com).")
            return
        }
        if (cleanEmail == acc.email) {
            onDone("That's your own email — use Personal Sync Room below.")
            return
        }

        val roomCode = pairRoomCodeForEmails(acc.email, cleanEmail)
        if (_friends.value.any { it.roomCode == roomCode }) {
            onDone(null)
            return
        }

        val members = listOf(acc.email, cleanEmail).sorted()
        val myName = friendLabelRaw.trim()
            .ifBlank { acc.displayName }
            .ifBlank { acc.email.substringBefore("@") }
            .take(MAX_LABEL_LEN)
            .ifBlank { "User" }

        val path = "pairInvites/$roomCode"
        scope.launch {
            try {
                val docRef = firestore.collection("pairInvites").document(roomCode)
                val payload = hashMapOf<String, Any>(
                    "roomCode" to roomCode,
                    "memberEmails" to members,
                    "createdByUid" to acc.uid,
                    "createdByEmail" to acc.email,
                    "createdByName" to myName,
                    "otherEmail" to cleanEmail,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                docRef.set(payload).await()
                withContext(Dispatchers.Main) { onDone(null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val alreadyExists = _friends.value.any { it.roomCode == roomCode } || try {
                    firestore.collection("pairInvites").document(roomCode).get().await().exists()
                } catch (_: Throwable) {
                    false
                }
                if (alreadyExists) {
                    withContext(Dispatchers.Main) { onDone(null) }
                } else {
                    logFirestoreError(t, FirestoreOperationType.CREATE, path)
                    withContext(Dispatchers.Main) {
                        onDone("Could not save friend. Check your connection and try again.")
                    }
                }
            }
        }
    }

    fun removeFriend(friendId: String) {
        val acc = _account.value
        val firestore = db ?: return
        if (!acc.signedIn || acc.uid.isBlank() || friendId.isBlank()) return
        val path = "pairInvites/$friendId"
        scope.launch {
            try {
                firestore.collection("pairInvites")
                    .document(friendId)
                    .delete()
                    .await()
            } catch (t: Throwable) {
                logFirestoreError(t, FirestoreOperationType.DELETE, path)
            }
        }
    }

    fun clearError() {
        _account.value = _account.value.copy(error = null)
    }

    private fun logFirestoreError(
        error: Throwable,
        operationType: FirestoreOperationType,
        path: String?,
    ) {
        val user = auth?.currentUser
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

    fun close() {
        RoomInviteNotifier.onRemoteInviteCancelled = null
        detachFriendsListener()
        authListener?.let { auth?.removeAuthStateListener(it) }
        authListener = null
        scope.cancel()
    }
}
