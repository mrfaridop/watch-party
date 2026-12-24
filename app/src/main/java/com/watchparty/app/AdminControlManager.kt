package com.watchparty.app

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class AdminRemoteSettings(
    val broadcastEnabled: Boolean = false,
    val broadcastId: String = "",
    val broadcastTitle: String = "",
    val broadcastMessage: String = "",
    val maintenanceEnabled: Boolean = false,
    val maintenanceMessage: String = "",
    val minSupportedVersionCode: Int = 0,
    val opusPriorityEnabled: Boolean = true,
    val inviteNotificationsEnabled: Boolean = true,
    val maxQueueSize: Int = 50,
    val cloudflareTurnEndpoint: String = "",
)

data class BlockedUserInfo(
    val uid: String,
    val email: String,
    val displayName: String,
    val reason: String,
)

data class CoAdminInfo(
    val uid: String,
    val email: String,
    val displayName: String,
)

data class AdminControlState(
    val remoteSettings: AdminRemoteSettings = AdminRemoteSettings(),
    val myBlockInfo: BlockedUserInfo? = null,
    val isPrimaryAdmin: Boolean = false,
    val isCoAdmin: Boolean = false,
    val blockedUsers: List<BlockedUserInfo> = emptyList(),
    val coAdmins: List<CoAdminInfo> = emptyList(),
    val loadingAdminData: Boolean = false,
    val savingSettings: Boolean = false,
    val actionBusyUid: String? = null,
    val error: String? = null,
    val policyLoaded: Boolean = false,
    val policyLoadedUid: String = "",
) {
    val isAdmin: Boolean get() = isPrimaryAdmin || isCoAdmin
}

class AdminControlManager {

    companion object {
        private const val TAG = "WatchPartyAdminCtrl"
        private const val PRIMARY_ADMIN_EMAIL = "mrfaridop@gmail.com"
        private const val CONFIG_COL = "appConfig"
        private const val SETTINGS_DOC = "adminSettings"
        private const val BLOCKED_COL = "blockedUsers"
        private const val ADMINS_COL = "admins"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(AdminControlState())
    val state: StateFlow<AdminControlState> = _state.asStateFlow()

    private fun applyRuntimeFlags(settings: AdminRemoteSettings) {
        YoutubeResolver.preferOpusHigh = settings.opusPriorityEnabled
        AgoraTokenProvider.updateEndpoint(settings.cloudflareTurnEndpoint)
    }

    fun clearSession() {
        _state.value = AdminControlState()
        YoutubeResolver.preferOpusHigh = true
        AgoraTokenProvider.updateEndpoint("")
    }

    /**
     * Loads global adminSettings and current user's block status once on launch/sign-in.
     * Costs only 1–2 Firestore reads per session.
     */
    fun refreshAppPolicy(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        forceServer: Boolean = false,
        onInviteFlag: (Boolean) -> Unit = {},
    ) {
        val user = auth?.currentUser
        if (firestore == null || auth == null || user == null) {
            clearSession()
            onInviteFlag(true)
            return
        }
        val myEmail = user.email?.trim()?.lowercase().orEmpty()
        val primary = user.isEmailVerified && myEmail == PRIMARY_ADMIN_EMAIL
        _state.value = _state.value.copy(isPrimaryAdmin = primary)

        scope.launch {
            var loadedSettings = _state.value.remoteSettings
            var blockInfo: BlockedUserInfo? = null
            var coAdmin = false

            // 1) Load global adminSettings
            try {
                val docRef = firestore.collection(CONFIG_COL).document(SETTINGS_DOC)
                val snap = if (forceServer) {
                    try {
                        docRef.get(Source.SERVER).await()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        docRef.get().await()
                    }
                } else {
                    docRef.get().await()
                }
                if (snap.exists()) {
                    loadedSettings = AdminRemoteSettings(
                        broadcastEnabled = snap.getBoolean("broadcastEnabled") ?: false,
                        broadcastId = snap.getString("broadcastId").orEmpty().trim(),
                        broadcastTitle = snap.getString("broadcastTitle").orEmpty().trim(),
                        broadcastMessage = snap.getString("broadcastMessage").orEmpty().trim(),
                        maintenanceEnabled = snap.getBoolean("maintenanceEnabled") ?: false,
                        maintenanceMessage = snap.getString("maintenanceMessage").orEmpty().trim(),
                        minSupportedVersionCode = (snap.getLong("minSupportedVersionCode") ?: 0L)
                            .toInt()
                            .coerceIn(0, 1_000_000),
                        opusPriorityEnabled = snap.getBoolean("opusPriorityEnabled") ?: true,
                        inviteNotificationsEnabled = snap.getBoolean("inviteNotificationsEnabled") ?: true,
                        maxQueueSize = (snap.getLong("maxQueueSize") ?: 50L).toInt().coerceIn(5, 50),
                        cloudflareTurnEndpoint = snap.getString("cloudflareTurnEndpoint").orEmpty().trim().take(256),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.GET, "$CONFIG_COL/$SETTINGS_DOC")
            }

            // 2) Check whether this user is blocked (primary owner is never blocked)
            var blockCheckFailed = false
            if (!primary && user.uid.isNotBlank()) {
                try {
                    val bRef = firestore.collection(BLOCKED_COL).document(user.uid)
                    val bSnap = if (forceServer) {
                        try {
                            bRef.get(Source.SERVER).await()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            bRef.get().await()
                        }
                    } else {
                        bRef.get().await()
                    }
                    if (bSnap.exists()) {
                        blockInfo = BlockedUserInfo(
                            uid = bSnap.getString("uid").orEmpty().ifBlank { user.uid },
                            email = bSnap.getString("email").orEmpty().ifBlank { myEmail },
                            displayName = bSnap.getString("displayName").orEmpty().ifBlank { "User" },
                            reason = bSnap.getString("reason").orEmpty().trim(),
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Do not grant Co-Admin gate bypass if block status failed to load.
                    blockCheckFailed = true
                }
            }

            // 3) Check Co-Admin role marker when verified, non-primary, and not blocked
            if (!primary && blockInfo == null && !blockCheckFailed && user.isEmailVerified && user.uid.isNotBlank()) {
                try {
                    val aRef = firestore.collection(ADMINS_COL).document(user.uid)
                    val aSnap = if (forceServer) {
                        try {
                            aRef.get(Source.SERVER).await()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            aRef.get().await()
                        }
                    } else {
                        aRef.get().await()
                    }
                    coAdmin = aSnap.exists()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }

            applyRuntimeFlags(loadedSettings)
            onInviteFlag(loadedSettings.inviteNotificationsEnabled)
            _state.value = _state.value.copy(
                remoteSettings = loadedSettings,
                myBlockInfo = blockInfo,
                isPrimaryAdmin = primary,
                isCoAdmin = coAdmin,
                policyLoaded = true,
                policyLoadedUid = user.uid,
            )
        }
    }

    /** Admin-only bounded one-time fetch of blocked users and co-admins. */
    fun loadAdminLists(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        val user = auth?.currentUser
        if (firestore == null || auth == null || user == null) return
        val primary = user.isEmailVerified && user.email?.trim()?.lowercase() == PRIMARY_ADMIN_EMAIL
        _state.value = _state.value.copy(loadingAdminData = true, error = null, isPrimaryAdmin = primary)

        scope.launch {
            var blocked = _state.value.blockedUsers
            var admins = _state.value.coAdmins
            var firstErr: String? = null

            try {
                val bQuery = firestore.collection(BLOCKED_COL).limit(100)
                val bSnap = try {
                    bQuery.get(Source.SERVER).await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    bQuery.get().await()
                }
                blocked = bSnap.documents.mapNotNull { doc ->
                    val uid = doc.getString("uid")?.takeIf { it.isNotBlank() } ?: doc.id
                    val email = doc.getString("email").orEmpty()
                    val name = doc.getString("displayName")?.takeIf { it.isNotBlank() } ?: "User"
                    val reason = doc.getString("reason").orEmpty()
                    BlockedUserInfo(uid = uid, email = email, displayName = name, reason = reason)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.LIST, BLOCKED_COL)
                firstErr = t.message?.take(90)
            }

            if (primary) {
                try {
                    val aQuery = firestore.collection(ADMINS_COL).limit(50)
                    val aSnap = try {
                        aQuery.get(Source.SERVER).await()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        aQuery.get().await()
                    }
                    admins = aSnap.documents.mapNotNull { doc ->
                        val uid = doc.getString("uid")?.takeIf { it.isNotBlank() } ?: doc.id
                        val email = doc.getString("email").orEmpty()
                        val name = doc.getString("displayName")?.takeIf { it.isNotBlank() } ?: email.substringBefore("@").ifBlank { "Admin" }
                        CoAdminInfo(uid = uid, email = email, displayName = name)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    logFirestoreError(auth, t, FirestoreOperationType.LIST, ADMINS_COL)
                    if (firstErr == null) firstErr = t.message?.take(90)
                }
            }

            _state.value = _state.value.copy(
                blockedUsers = blocked,
                coAdmins = admins,
                loadingAdminData = false,
                error = firstErr,
            )
        }
    }

    fun saveRemoteSettings(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        draft: AdminRemoteSettings,
        regenerateBroadcastId: Boolean,
        onInviteFlag: (Boolean) -> Unit = {},
        onDone: (String?) -> Unit = {},
    ) {
        val user = auth?.currentUser
        if (firestore == null || auth == null || user == null) {
            onDone("Please sign in with Google first.")
            return
        }
        val cleanTitle = draft.broadcastTitle.trim().take(80)
        val cleanMsg = draft.broadcastMessage.trim().take(400)
        if (draft.broadcastEnabled && cleanTitle.isBlank() && cleanMsg.isBlank()) {
            onDone("Enter a broadcast title or message before enabling.")
            return
        }
        val cleanMaint = draft.maintenanceMessage.trim().take(300)
        val cleanMinBuild = draft.minSupportedVersionCode.coerceIn(0, 1_000_000)
        val cleanQueue = draft.maxQueueSize.coerceIn(5, 50)
        val rawTurnUrl = draft.cloudflareTurnEndpoint.trim().take(256)
        if (rawTurnUrl.isNotEmpty() && !rawTurnUrl.startsWith("https://")) {
            onDone("Agora Worker URL must start with https://.")
            return
        }
        val nextBroadcastId = when {
            !draft.broadcastEnabled -> draft.broadcastId.replace(Regex("[^a-zA-Z0-9_\\-]"), "").take(64)
            regenerateBroadcastId || draft.broadcastId.isBlank() ->
                "bc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().replace("-", "").take(6)}"
            else -> draft.broadcastId.replace(Regex("[^a-zA-Z0-9_\\-]"), "").take(64)
        }

        val normalized = draft.copy(
            broadcastId = nextBroadcastId,
            broadcastTitle = cleanTitle,
            broadcastMessage = cleanMsg,
            maintenanceMessage = cleanMaint,
            minSupportedVersionCode = cleanMinBuild,
            maxQueueSize = cleanQueue,
            cloudflareTurnEndpoint = rawTurnUrl,
        )

        _state.value = _state.value.copy(savingSettings = true, error = null)
        scope.launch {
            val path = "$CONFIG_COL/$SETTINGS_DOC"
            try {
                val payload = hashMapOf<String, Any>(
                    "broadcastEnabled" to normalized.broadcastEnabled,
                    "broadcastId" to normalized.broadcastId,
                    "broadcastTitle" to normalized.broadcastTitle,
                    "broadcastMessage" to normalized.broadcastMessage,
                    "maintenanceEnabled" to normalized.maintenanceEnabled,
                    "maintenanceMessage" to normalized.maintenanceMessage,
                    "minSupportedVersionCode" to normalized.minSupportedVersionCode,
                    "opusPriorityEnabled" to normalized.opusPriorityEnabled,
                    "inviteNotificationsEnabled" to normalized.inviteNotificationsEnabled,
                    "maxQueueSize" to normalized.maxQueueSize,
                    "cloudflareTurnEndpoint" to normalized.cloudflareTurnEndpoint,
                    "updatedByUid" to user.uid,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                firestore.collection(CONFIG_COL).document(SETTINGS_DOC).set(payload).await()
                applyRuntimeFlags(normalized)
                onInviteFlag(normalized.inviteNotificationsEnabled)
                _state.value = _state.value.copy(
                    remoteSettings = normalized,
                    savingSettings = false,
                    error = null,
                )
                withContext(Dispatchers.Main) { onDone(null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.WRITE, path)
                _state.value = _state.value.copy(savingSettings = false)
                withContext(Dispatchers.Main) {
                    onDone("Couldn't save settings: ${t.message?.take(90) ?: "permission error"}")
                }
            }
        }
    }

    fun blockUser(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        uid: String,
        email: String,
        displayName: String,
        reason: String,
        onDone: (String?) -> Unit = {},
    ) {
        val actor = auth?.currentUser
        val cleanUid = uid.trim()
        val cleanEmail = email.trim().lowercase()
        if (firestore == null || auth == null || actor == null || cleanUid.isBlank()) {
            onDone("Invalid user.")
            return
        }
        if (cleanUid == actor.uid || cleanEmail == PRIMARY_ADMIN_EMAIL) {
            onDone("Cannot block the Primary Admin.")
            return
        }
        val safeName = displayName.trim().take(48).ifBlank { "User" }
        val safeReason = reason.trim().take(200).ifBlank { "Blocked by Admin" }
        _state.value = _state.value.copy(actionBusyUid = cleanUid)

        scope.launch {
            val path = "$BLOCKED_COL/$cleanUid"
            try {
                val payload = hashMapOf<String, Any>(
                    "uid" to cleanUid,
                    "email" to cleanEmail,
                    "displayName" to safeName,
                    "reason" to safeReason,
                    "blockedByUid" to actor.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                firestore.collection(BLOCKED_COL).document(cleanUid).set(payload).await()
                val entry = BlockedUserInfo(cleanUid, cleanEmail, safeName, safeReason)
                val updated = (_state.value.blockedUsers.filterNot { it.uid == cleanUid } + entry)
                _state.value = _state.value.copy(blockedUsers = updated, actionBusyUid = null)
                withContext(Dispatchers.Main) { onDone(null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.CREATE, path)
                _state.value = _state.value.copy(actionBusyUid = null)
                withContext(Dispatchers.Main) { onDone("Block failed: ${t.message?.take(80) ?: "error"}") }
            }
        }
    }

    fun unblockUser(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        uid: String,
        onDone: (String?) -> Unit = {},
    ) {
        val cleanUid = uid.trim()
        if (firestore == null || auth == null || cleanUid.isBlank()) {
            onDone("Invalid user.")
            return
        }
        _state.value = _state.value.copy(actionBusyUid = cleanUid)

        scope.launch {
            val path = "$BLOCKED_COL/$cleanUid"
            try {
                firestore.collection(BLOCKED_COL).document(cleanUid).delete().await()
                _state.value = _state.value.copy(
                    blockedUsers = _state.value.blockedUsers.filterNot { it.uid == cleanUid },
                    actionBusyUid = null,
                )
                withContext(Dispatchers.Main) { onDone(null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.DELETE, path)
                _state.value = _state.value.copy(actionBusyUid = null)
                withContext(Dispatchers.Main) { onDone("Unblock failed.") }
            }
        }
    }

    fun addCoAdmin(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        uid: String,
        email: String,
        displayName: String,
        onDone: (String?) -> Unit = {},
    ) {
        val actor = auth?.currentUser
        val cleanUid = uid.trim()
        val cleanEmail = email.trim().lowercase()
        if (firestore == null || auth == null || actor == null || cleanUid.isBlank()) {
            onDone("Invalid user.")
            return
        }
        if (actor.email?.trim()?.lowercase() != PRIMARY_ADMIN_EMAIL) {
            onDone("Only the Primary Admin can add Co-Admins.")
            return
        }
        if (cleanUid == actor.uid) {
            onDone("You are already the Primary Admin.")
            return
        }
        val safeName = displayName.trim().take(48).ifBlank { "Admin" }
        _state.value = _state.value.copy(actionBusyUid = cleanUid)

        scope.launch {
            val path = "$ADMINS_COL/$cleanUid"
            try {
                val payload = hashMapOf<String, Any>(
                    "uid" to cleanUid,
                    "email" to cleanEmail,
                    "displayName" to safeName,
                    "addedByUid" to actor.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                firestore.collection(ADMINS_COL).document(cleanUid).set(payload).await()
                val entry = CoAdminInfo(cleanUid, cleanEmail, safeName)
                val updated = (_state.value.coAdmins.filterNot { it.uid == cleanUid } + entry)
                _state.value = _state.value.copy(coAdmins = updated, actionBusyUid = null)
                withContext(Dispatchers.Main) { onDone(null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.CREATE, path)
                _state.value = _state.value.copy(actionBusyUid = null)
                withContext(Dispatchers.Main) { onDone("Couldn't add Co-Admin.") }
            }
        }
    }

    fun removeCoAdmin(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        uid: String,
        onDone: (String?) -> Unit = {},
    ) {
        val actor = auth?.currentUser
        val cleanUid = uid.trim()
        if (firestore == null || auth == null || actor == null || cleanUid.isBlank()) {
            onDone("Invalid user.")
            return
        }
        if (actor.email?.trim()?.lowercase() != PRIMARY_ADMIN_EMAIL) {
            onDone("Only the Primary Admin can remove Co-Admins.")
            return
        }
        _state.value = _state.value.copy(actionBusyUid = cleanUid)

        scope.launch {
            val path = "$ADMINS_COL/$cleanUid"
            try {
                firestore.collection(ADMINS_COL).document(cleanUid).delete().await()
                _state.value = _state.value.copy(
                    coAdmins = _state.value.coAdmins.filterNot { it.uid == cleanUid },
                    actionBusyUid = null,
                )
                withContext(Dispatchers.Main) { onDone(null) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.DELETE, path)
                _state.value = _state.value.copy(actionBusyUid = null)
                withContext(Dispatchers.Main) { onDone("Couldn't remove Co-Admin.") }
            }
        }
    }

    private fun logFirestoreError(
        auth: FirebaseAuth,
        error: Throwable,
        operationType: FirestoreOperationType,
        path: String,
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
                    put("providerInfo", providers)
                },
            )
        }
        Log.e(TAG, "Firestore Error: $errInfo")
    }

    fun close() {
        scope.cancel()
    }
}
