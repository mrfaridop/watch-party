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
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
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
import java.security.MessageDigest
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

class GoogleSyncManager(private val appContext: Context) {

    companion object {
        private const val TAG = "WatchPartyGoogleSync"
        private const val ROOM_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private const val MAX_EMAIL_LEN = 160
        private const val MAX_LABEL_LEN = 48
        private const val MAX_FRIENDS_QUERY = 25L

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
    private val authGeneration = AtomicLong(0L)

    private val _account = MutableStateFlow(GoogleAccountState())
    val account: StateFlow<GoogleAccountState> = _account.asStateFlow()

    private val _friends = MutableStateFlow<List<SavedFriendPair>>(emptyList())
    val friends: StateFlow<List<SavedFriendPair>> = _friends.asStateFlow()

    init {
        initFirebase()
    }

    private fun resStr(id: Int): String = try {
        appContext.getString(id).trim()
    } catch (_: Throwable) {
        ""
    }

    private fun initFirebase() {
        val projectId = resStr(R.string.wp_firebase_project_id)
        val appId = resStr(R.string.wp_firebase_app_id)
        val apiKey = resStr(R.string.wp_firebase_api_key)
        val dbId = resStr(R.string.wp_firebase_db_id)
        val storageBucket = resStr(R.string.wp_firebase_storage_bucket)
        val senderId = resStr(R.string.wp_firebase_sender_id)
        webClientId = resStr(R.string.wp_google_web_client_id)

        if (projectId.isBlank() || appId.isBlank() || apiKey.isBlank() || webClientId.isBlank()) {
            _account.value = GoogleAccountState(configured = false)
            return
        }

        try {
            val existing = FirebaseApp.getApps(appContext).firstOrNull()
            val firebaseApp = existing ?: run {
                val builder = FirebaseOptions.Builder()
                    .setProjectId(projectId)
                    .setApplicationId(appId)
                    .setApiKey(apiKey)
                if (storageBucket.isNotBlank()) builder.setStorageBucket(storageBucket)
                if (senderId.isNotBlank()) builder.setGcmSenderId(senderId)
                FirebaseApp.initializeApp(appContext, builder.build())
            }

            val firebaseAuth = FirebaseAuth.getInstance(firebaseApp)
            val firestore = if (dbId.isNotBlank()) {
                FirebaseFirestore.getInstance(firebaseApp, dbId)
            } else {
                FirebaseFirestore.getInstance(firebaseApp)
            }

            auth = firebaseAuth
            db = firestore
            _account.value = GoogleAccountState(configured = true)

            testConnection()

            val listener = FirebaseAuth.AuthStateListener { fa ->
                onAuthChanged(fa.currentUser)
            }
            authListener = listener
            firebaseAuth.addAuthStateListener(listener)
        } catch (t: Throwable) {
            Log.e(TAG, "Firebase init failed", t)
            _account.value = GoogleAccountState(
                configured = false,
                error = "Google sync initialize nahi ho paya.",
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
            authGeneration.incrementAndGet()
            lastBoundUid = null
            lastBoundEmail = null
            detachFriendsListener()
            _friends.value = emptyList()
            _account.value = GoogleAccountState(configured = true, signedIn = false)
            return
        }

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
            scope.launch {
                ensureUserProfile(user.uid, email, display)
                if (authGeneration.get() == gen && auth?.currentUser?.uid == user.uid) {
                    attachFriendsListener(email)
                }
            }
        }
    }

    private fun detachFriendsListener() {
        friendsListener?.remove()
        friendsListener = null
    }

    private suspend fun ensureUserProfile(uid: String, email: String, displayName: String) {
        val firestore = db ?: return
        val path = "users/$uid"
        val docRef = firestore.collection("users").document(uid)
        try {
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
                val existingName = snap.getString("displayName").orEmpty()
                if (existingName != safeName) {
                    docRef.update(
                        mapOf(
                            "displayName" to safeName,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        ),
                    ).await()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logFirestoreError(t, FirestoreOperationType.WRITE, path)
        }
    }

    private fun attachFriendsListener(myEmail: String) {
        val firestore = db ?: return
        val path = "pairInvites"
        detachFriendsListener()
        friendsListener = firestore
            .collection("pairInvites")
            .whereArrayContains("memberEmails", myEmail)
            .limit(MAX_FRIENDS_QUERY)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    logFirestoreError(error, FirestoreOperationType.LIST, path)
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    val roomCode = doc.getString("roomCode") ?: return@mapNotNull null
                    val createdByEmail = doc.getString("createdByEmail")?.trim()?.lowercase().orEmpty()
                    val createdByName = doc.getString("createdByName")?.trim().orEmpty()
                    val otherEmail = doc.getString("otherEmail")?.trim()?.lowercase().orEmpty()
                    val activeByEmail = doc.getString("activeByEmail")?.trim()?.lowercase().orEmpty()
                    val activeByName = doc.getString("activeByName")?.trim().orEmpty()
                    val activeAtMs = doc.getLong("activeAtMs") ?: 0L

                    val friendEmail = if (createdByEmail == myEmail) otherEmail else createdByEmail
                    if (friendEmail.isBlank()) return@mapNotNull null

                    val friendIsActive = activeByEmail == friendEmail && activeAtMs > 0L
                    val baseLabel = if (createdByEmail == myEmail) {
                        friendEmail.substringBefore("@")
                    } else {
                        createdByName.ifBlank { friendEmail.substringBefore("@") }
                    }
                    val label = if (friendIsActive && activeByName.isNotBlank()) activeByName else baseLabel
                    SavedFriendPair(
                        id = doc.id,
                        friendEmail = friendEmail,
                        friendLabel = label,
                        roomCode = roomCode,
                        friendActiveAtMs = if (friendIsActive) activeAtMs else 0L,
                    )
                }?.sortedWith(
                    compareByDescending<SavedFriendPair> { it.friendActiveAtMs }
                        .thenBy { it.friendLabel.lowercase() },
                ) ?: emptyList()
                _friends.value = list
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
                error = "Google login abhi configured nahi hai.",
            )
            return
        }

        _account.value = _account.value.copy(loading = true, error = null)

        scope.launch {
            try {
                val result = try {
                    val credentialManager = CredentialManager.create(activity)
                    val idToken = requestGoogleIdToken(activity, credentialManager)
                    val cred = GoogleAuthProvider.getCredential(idToken, null)
                    firebaseAuth.signInWithCredential(cred).await()
                } catch (cancel: GetCredentialCancellationException) {
                    throw cancel
                } catch (credErr: GetCredentialException) {
                    Log.w(TAG, "CredentialManager failed (${credErr.type}: ${credErr.message}), falling back to browser OAuth")
                    signInViaFirebaseOAuthProvider(activity, firebaseAuth)
                }

                val signedName = result.user?.displayName?.trim().orEmpty()
                if (signedName.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        onSuccessName(signedName.take(24))
                    }
                }
                _account.value = _account.value.copy(loading = false, error = null)
            } catch (_: GetCredentialCancellationException) {
                _account.value = _account.value.copy(loading = false, error = null)
            } catch (t: Throwable) {
                Log.e(TAG, "Google sign-in failed", t)
                val msg = t.message.orEmpty()
                if (msg.contains("canceled", ignoreCase = true) || msg.contains("cancelled", ignoreCase = true)) {
                    _account.value = _account.value.copy(loading = false, error = null)
                } else {
                    _account.value = _account.value.copy(
                        loading = false,
                        error = "Google login fail hua: ${msg.take(120).ifBlank { "dobara try karo" }}",
                    )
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
        throw IllegalStateException("Google ID token nahi mila.")
    }

    fun signOut(activity: Activity? = null) {
        authGeneration.incrementAndGet()
        lastBoundUid = null
        lastBoundEmail = null
        detachFriendsListener()
        auth?.signOut()
        _friends.value = emptyList()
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
            onDone("Pehle Google se login karo.")
            return
        }

        val cleanEmail = friendEmailRaw.trim().lowercase()
        if (cleanEmail.length < 5 || cleanEmail.length > MAX_EMAIL_LEN || !EMAIL_REGEX.matches(cleanEmail)) {
            onDone("Sahi Google email daalo (e.g. dost@gmail.com).")
            return
        }
        if (cleanEmail == acc.email) {
            onDone("Apna khud ka email hai — neeche 'Same Gmail room' use karo.")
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
                        onDone("Friend save nahi ho paya. Internet ya Google login check karo.")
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
        detachFriendsListener()
        authListener?.let { auth?.removeAuthStateListener(it) }
        authListener = null
        scope.cancel()
    }
}
