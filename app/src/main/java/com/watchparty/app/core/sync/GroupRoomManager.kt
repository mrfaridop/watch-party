package com.watchparty.app.core.sync

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.ListenerRegistration
import com.watchparty.app.IncomingRoomInvite
import com.watchparty.app.RoomInviteNotifier
import com.watchparty.app.ServerClock
import com.watchparty.app.core.db.GroupRoomRecord
import com.watchparty.app.core.db.WatchPartyDb
import com.watchparty.app.core.push.WatchPartyFirebase
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom

/**
 * Syncs Group Watch Party rooms (`3..12` members) in `/groupInvites/{roomCode}`
 * backed by local SQLite persistence in `group_rooms`.
 */
object GroupRoomManager {
    private const val TAG = "GroupRoomManager"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val rng = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var listener: ListenerRegistration? = null
    private var listeningEmail: String = ""
    private val lastRungInviteByGroup = ConcurrentHashMap<String, String>()

    private val _groups = MutableStateFlow<List<GroupRoomRecord>>(emptyList())
    val groupsFlow: StateFlow<List<GroupRoomRecord>> = _groups.asStateFlow()

    private val _cloudStatus = MutableStateFlow("")
    val cloudStatusFlow: StateFlow<String> = _cloudStatus.asStateFlow()

    fun generateGroupRoomCode(): String {
        val sb = StringBuilder(12)
        repeat(12) {
            sb.append(ALPHABET[rng.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }

    fun loadLocal(context: Context) {
        scope.launch {
            try {
                _groups.value = WatchPartyDb.get(context).loadGroupRooms()
            } catch (_: Throwable) {
            }
        }
    }

    fun startListening(context: Context, myEmail: String) {
        val cleanEmail = myEmail.trim().lowercase()
        loadLocal(context)
        if (cleanEmail.isBlank()) return
        if (listeningEmail == cleanEmail && listener != null) return
        stopListening()
        listeningEmail = cleanEmail
        val db = WatchPartyFirebase.firestore(context) ?: return
        try {
            listener = db.collection("groupInvites")
                .whereArrayContains("memberEmails", cleanEmail)
                .limit(25)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        _cloudStatus.value = if (err.message?.contains("PERMISSION_DENIED", true) == true) {
                            "Local only (deploy rules)"
                        } else {
                            ""
                        }
                        Log.w(TAG, "groupInvites listener skipped: ${err.message}")
                        return@addSnapshotListener
                    }
                    _cloudStatus.value = "Synced"
                    if (snap == null) return@addSnapshotListener
                    scope.launch {
                        val localDb = WatchPartyDb.get(context)
                        for (doc in snap.documents) {
                            val code = doc.getString("roomCode")?.trim()?.uppercase().orEmpty()
                            if (code.length != 12) continue
                            val title = doc.getString("title")?.trim().orEmpty().ifBlank { "Group Party" }
                            @Suppress("UNCHECKED_CAST")
                            val members = (doc.get("memberEmails") as? List<String>).orEmpty()
                                .map { it.trim().lowercase() }
                                .filter { it.isNotBlank() }
                                .distinct()
                            val creator = doc.getString("createdByEmail")?.trim()?.lowercase().orEmpty()
                            val activeAt = doc.getLong("activeAtMs") ?: 0L
                            localDb.upsertGroupRoom(
                                GroupRoomRecord(
                                    roomCode = code,
                                    title = title,
                                    memberEmails = members,
                                    createdByEmail = creator,
                                    lastActiveMs = activeAt,
                                ),
                            )
                            val inviteStatus = doc.getString("inviteStatus").orEmpty()
                            val inviteId = doc.getString("inviteId").orEmpty().trim()
                            val inviteByEmail = doc.getString("inviteByEmail")?.trim()?.lowercase().orEmpty()
                            val inviteByName = doc.getString("inviteByName")?.trim().orEmpty().ifBlank { title }
                            val inviteAtMs = doc.getLong("inviteAtMs") ?: 0L
                            val nowMs = ServerClock.nowMs()
                            val isFresh = inviteAtMs > 0L && (nowMs - inviteAtMs) in -30_000L..120_000L
                            if (inviteStatus == "ringing" &&
                                inviteId.isNotBlank() &&
                                inviteByEmail.isNotBlank() &&
                                inviteByEmail != cleanEmail &&
                                isFresh &&
                                com.watchparty.app.core.keepalive.PresenceService.activeRoomCode != code &&
                                lastRungInviteByGroup.put(code, inviteId) != inviteId &&
                                RoomInviteNotifier.claimInviteNotification(code, inviteId)
                            ) {
                                RoomInviteNotifier.showIncomingInviteNotification(
                                    context = context.applicationContext,
                                    invite = IncomingRoomInvite(
                                        inviteId = inviteId,
                                        roomCode = code,
                                        fromEmail = inviteByEmail,
                                        fromName = "$inviteByName ($title)".take(48),
                                        inviteAtMs = inviteAtMs,
                                        isGroup = true,
                                    ),
                                )
                            } else if (inviteStatus != "ringing" &&
                                RoomInviteNotifier.releaseInviteNotification(code, inviteId)
                            ) {
                                RoomInviteNotifier.cancelNotification(context.applicationContext, code)
                            }
                        }
                        _groups.value = localDb.loadGroupRooms()
                    }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to attach groupInvites listener: ${t.message}")
        }
    }

    fun stopListening() {
        try {
            listener?.remove()
        } catch (_: Throwable) {
        }
        listener = null
        listeningEmail = ""
    }

    fun createGroup(
        context: Context,
        title: String,
        myEmail: String,
        myName: String,
        friendEmails: List<String>,
        onDone: (GroupRoomRecord?, String?) -> Unit,
    ) {
        val cleanTitle = title.trim().take(64).ifBlank { "Watch Party Squad" }
        val cleanMe = myEmail.trim().lowercase()
        val members = (listOf(cleanMe) + friendEmails.map { it.trim().lowercase() })
            .filter { it.contains("@") }
            .distinct()
            .sorted()
            .take(12)
        if (cleanMe.isBlank() || members.size < 2) {
            onDone(null, "Select at least 1 friend to create a group")
            return
        }
        val code = generateGroupRoomCode()
        val now = System.currentTimeMillis()
        val record = GroupRoomRecord(
            roomCode = code,
            title = cleanTitle,
            memberEmails = members,
            createdByEmail = cleanMe,
            lastActiveMs = now,
        )
        scope.launch {
            val localDb = WatchPartyDb.get(context)
            localDb.upsertGroupRoom(record)
            _groups.value = localDb.loadGroupRooms()

            val uid = WatchPartyFirebase.auth(context)?.currentUser?.uid
            val firestore = WatchPartyFirebase.firestore(context)
            var note: String? = null
            if (!uid.isNullOrBlank() && firestore != null) {
                try {
                    firestore.collection("groupInvites").document(code).set(
                        hashMapOf<String, Any>(
                            "roomCode" to code,
                            "title" to cleanTitle,
                            "memberEmails" to members,
                            "createdByUid" to uid,
                            "createdByEmail" to cleanMe,
                            "createdByName" to myName.trim().ifBlank { "Host" }.take(48),
                            "activeByEmail" to cleanMe,
                            "activeByName" to myName.trim().ifBlank { "Host" }.take(48),
                            "activeAtMs" to now,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                } catch (t: Throwable) {
                    note = "Saved locally; deploy updated firestore.rules for cloud group sync"
                    Log.w(TAG, "groupInvites create skipped: ${t.message}")
                }
            }
            onDone(record, note)
        }
    }

    fun ringGroup(
        context: Context,
        roomCode: String,
        myEmail: String,
        myName: String,
    ) {
        val code = roomCode.trim().uppercase()
        if (code.length != 12) return
        val cleanMe = myEmail.trim().lowercase()
        val inviteId = "g-${System.currentTimeMillis()}"
        scope.launch {
            val firestore = WatchPartyFirebase.firestore(context) ?: return@launch
            try {
                firestore.collection("groupInvites").document(code).update(
                    mapOf(
                        "inviteId" to inviteId,
                        "inviteByEmail" to cleanMe,
                        "inviteByName" to myName.trim().ifBlank { "Host" }.take(48),
                        "inviteAtMs" to System.currentTimeMillis(),
                        "inviteStatus" to "ringing",
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ),
                ).await()
            } catch (_: Throwable) {
            }
        }
    }

    fun deleteGroupLocal(context: Context, roomCode: String) {
        scope.launch {
            val localDb = WatchPartyDb.get(context)
            localDb.deleteGroupRoom(roomCode)
            _groups.value = localDb.loadGroupRooms()
        }
    }
}
