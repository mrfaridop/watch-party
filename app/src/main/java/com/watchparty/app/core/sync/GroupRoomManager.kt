package com.watchparty.app.core.sync

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.watchparty.app.IncomingRoomInvite
import com.watchparty.app.RoomInviteNotifier
import com.watchparty.app.ServerClock
import com.watchparty.app.core.db.GroupRoomRecord
import com.watchparty.app.core.db.WatchPartyDb
import com.watchparty.app.core.push.WatchPartyFirebase
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom

/**
 * Syncs Group Watch Party rooms (`3..12` members) in `/groupInvites/{roomCode}`
 * backed by local SQLite persistence in `group_rooms`.
 */
object GroupRoomManager {
    private const val TAG = "GroupRoomManager"
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val QUERY_LIMIT = 25L
    private const val PREFS_NAME = "wp_group_room_prefs"
    private const val KEY_DISMISSED_CODES = "dismissed_codes"
    private const val KEY_PENDING_DELETE_CODES = "pending_delete_codes"
    private const val KEY_LOCAL_ONLY_CODES = "local_only_codes"
    private val rng = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dbMutex = Mutex()
    private val prefsLock = Any()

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

    private fun loadCodeSet(context: Context, key: String): MutableSet<String> {
        synchronized(prefsLock) {
            val prefs = runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }.getOrNull() ?: return mutableSetOf()
            return prefs.getStringSet(key, emptySet()).orEmpty()
                .map { it.trim().uppercase() }
                .filter { it.isNotBlank() }
                .toMutableSet()
        }
    }

    private fun updateCodeSet(context: Context, key: String, transform: (MutableSet<String>) -> Unit) {
        synchronized(prefsLock) {
            val prefs = runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }.getOrNull() ?: return
            val next = prefs.getStringSet(key, emptySet()).orEmpty()
                .map { it.trim().uppercase() }
                .filter { it.isNotBlank() }
                .toMutableSet()
            transform(next)
            prefs.edit().putStringSet(key, next.toSet()).apply()
        }
    }

    private fun removeLocalGroupStateLocked(
        appCtx: Context,
        localDb: WatchPartyDb,
        cleanCode: String,
    ) {
        localDb.deleteGroupRoom(cleanCode)
        lastRungInviteByGroup.remove(cleanCode)
        RoomInviteNotifier.cancelNotification(appCtx, cleanCode)
    }

    private fun visibleGroups(context: Context, localDb: WatchPartyDb): List<GroupRoomRecord> {
        val hidden = loadCodeSet(context, KEY_DISMISSED_CODES) + loadCodeSet(context, KEY_PENDING_DELETE_CODES)
        return localDb.loadGroupRooms().filterNot { it.roomCode.trim().uppercase() in hidden }
    }

    private suspend fun tryDeleteGroupInCloud(context: Context, cleanCode: String) {
        val appCtx = context.applicationContext
        val uid = WatchPartyFirebase.auth(appCtx)?.currentUser?.uid
        val firestore = WatchPartyFirebase.firestore(appCtx)
        if (uid.isNullOrBlank() || firestore == null) return
        try {
            firestore.collection("groupInvites").document(cleanCode).delete().await()
            updateCodeSet(appCtx, KEY_PENDING_DELETE_CODES) { it.remove(cleanCode) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (fe: FirebaseFirestoreException) {
            if (fe.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                // Non-creator member cannot delete shared group doc for everyone; keep locally dismissed.
                updateCodeSet(appCtx, KEY_PENDING_DELETE_CODES) { it.remove(cleanCode) }
            }
            Log.w(TAG, "groupInvites cloud delete skipped for $cleanCode: ${fe.message}")
        } catch (t: Throwable) {
            Log.w(TAG, "groupInvites cloud delete failed for $cleanCode: ${t.message}")
        }
    }

    fun loadLocal(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            try {
                dbMutex.withLock {
                    _groups.value = visibleGroups(appCtx, WatchPartyDb.get(appCtx))
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun startListening(context: Context, myEmail: String) {
        val appCtx = context.applicationContext
        val cleanEmail = myEmail.trim().lowercase()
        loadLocal(appCtx)
        if (cleanEmail.isBlank()) return
        if (listeningEmail == cleanEmail && listener != null) return
        stopListening()
        listeningEmail = cleanEmail
        val db = WatchPartyFirebase.firestore(appCtx) ?: return
        try {
            listener = db.collection("groupInvites")
                .whereArrayContains("memberEmails", cleanEmail)
                .limit(QUERY_LIMIT)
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
                        val pendingRetryCodes = ArrayList<String>()
                        dbMutex.withLock {
                            val localDb = WatchPartyDb.get(appCtx)
                            val dismissed = loadCodeSet(appCtx, KEY_DISMISSED_CODES)
                            val pendingDeletes = loadCodeSet(appCtx, KEY_PENDING_DELETE_CODES)
                            val localOnly = loadCodeSet(appCtx, KEY_LOCAL_ONLY_CODES)
                            val cloudCodes = HashSet<String>(snap.documents.size)

                            for (change in snap.documentChanges) {
                                if (change.type == DocumentChange.Type.REMOVED) {
                                    val removedCode = (change.document.getString("roomCode") ?: change.document.id)
                                        .trim()
                                        .uppercase()
                                    if (removedCode.isNotBlank()) {
                                        removeLocalGroupStateLocked(appCtx, localDb, removedCode)
                                    }
                                }
                            }

                            for (doc in snap.documents) {
                                val code = doc.getString("roomCode")?.trim()?.uppercase().orEmpty()
                                if (code.length != 12) continue
                                cloudCodes.add(code)
                                if (code in pendingDeletes) {
                                    pendingRetryCodes.add(code)
                                }
                                if (code in dismissed || code in pendingDeletes) {
                                    removeLocalGroupStateLocked(appCtx, localDb, code)
                                    continue
                                }
                                if (code in localOnly) {
                                    updateCodeSet(appCtx, KEY_LOCAL_ONLY_CODES) { it.remove(code) }
                                }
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
                                        context = appCtx,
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
                                    RoomInviteNotifier.cancelNotification(appCtx, code)
                                }
                            }

                            if (!snap.metadata.isFromCache && !snap.metadata.hasPendingWrites()) {
                                if (snap.documents.size < QUERY_LIMIT.toInt()) {
                                    val refreshedLocalOnly = loadCodeSet(appCtx, KEY_LOCAL_ONLY_CODES)
                                    for (existing in localDb.loadGroupRooms()) {
                                        val existingCode = existing.roomCode.trim().uppercase()
                                        if (existingCode !in cloudCodes && existingCode !in refreshedLocalOnly) {
                                            removeLocalGroupStateLocked(appCtx, localDb, existingCode)
                                        }
                                    }
                                    // Clear local delete/dismiss markers once server snapshot confirms removal.
                                    updateCodeSet(appCtx, KEY_PENDING_DELETE_CODES) { it.retainAll(cloudCodes) }
                                    updateCodeSet(appCtx, KEY_DISMISSED_CODES) { it.retainAll(cloudCodes) }
                                }
                            }

                            _groups.value = visibleGroups(appCtx, localDb)
                        }
                        for (pendingCode in pendingRetryCodes) {
                            tryDeleteGroupInCloud(appCtx, pendingCode)
                        }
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
        val appCtx = context.applicationContext
        scope.launch {
            dbMutex.withLock {
                updateCodeSet(appCtx, KEY_DISMISSED_CODES) { it.remove(code) }
                updateCodeSet(appCtx, KEY_PENDING_DELETE_CODES) { it.remove(code) }
                // Protect against server-snapshot pruning while the initial cloud set() is in flight.
                updateCodeSet(appCtx, KEY_LOCAL_ONLY_CODES) { it.add(code) }
                val localDb = WatchPartyDb.get(appCtx)
                localDb.upsertGroupRoom(record)
                _groups.value = visibleGroups(appCtx, localDb)
            }

            val uid = WatchPartyFirebase.auth(appCtx)?.currentUser?.uid
            val firestore = WatchPartyFirebase.firestore(appCtx)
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
                    updateCodeSet(appCtx, KEY_LOCAL_ONLY_CODES) { it.remove(code) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    updateCodeSet(appCtx, KEY_LOCAL_ONLY_CODES) { it.add(code) }
                    note = "Saved locally; deploy updated firestore.rules for cloud group sync"
                    Log.w(TAG, "groupInvites create skipped: ${t.message}")
                }
            } else {
                updateCodeSet(appCtx, KEY_LOCAL_ONLY_CODES) { it.add(code) }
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

    /** Deletes a group locally (persisted) and removes `/groupInvites/{roomCode}` from Firestore when permitted. */
    fun deleteGroup(context: Context, roomCode: String) {
        val cleanCode = roomCode.trim().uppercase()
        if (cleanCode.isBlank()) return
        val appCtx = context.applicationContext
        scope.launch {
            dbMutex.withLock {
                updateCodeSet(appCtx, KEY_LOCAL_ONLY_CODES) { it.remove(cleanCode) }
                updateCodeSet(appCtx, KEY_DISMISSED_CODES) { it.add(cleanCode) }
                updateCodeSet(appCtx, KEY_PENDING_DELETE_CODES) { it.add(cleanCode) }
                val localDb = WatchPartyDb.get(appCtx)
                removeLocalGroupStateLocked(appCtx, localDb, cleanCode)
                _groups.value = visibleGroups(appCtx, localDb)
            }
            tryDeleteGroupInCloud(appCtx, cleanCode)
        }
    }
}
