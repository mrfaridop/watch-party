package com.watchparty.app.core.push

import android.content.Context
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared accessor for Watch Party's FirebaseApp and named Firestore database.
 */
object WatchPartyFirebase {
    fun app(context: Context): FirebaseApp? {
        return try {
            val appCtx = context.applicationContext
            FirebaseApp.getApps(appCtx).firstOrNull() ?: run {
                val projectId = appCtx.getString(R.string.wp_firebase_project_id).trim()
                val appId = appCtx.getString(R.string.wp_firebase_app_id).trim()
                val apiKey = appCtx.getString(R.string.wp_firebase_api_key).trim()
                val storageBucket = appCtx.getString(R.string.wp_firebase_storage_bucket).trim()
                val senderId = appCtx.getString(R.string.wp_firebase_sender_id).trim()
                if (projectId.isNotBlank() && appId.isNotBlank() && apiKey.isNotBlank()) {
                    val b = FirebaseOptions.Builder()
                        .setProjectId(projectId)
                        .setApplicationId(appId)
                        .setApiKey(apiKey)
                    if (storageBucket.isNotBlank()) b.setStorageBucket(storageBucket)
                    if (senderId.isNotBlank()) b.setGcmSenderId(senderId)
                    FirebaseApp.initializeApp(appCtx, b.build())
                } else {
                    FirebaseApp.initializeApp(appCtx)
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun auth(context: Context): FirebaseAuth? {
        val fbApp = app(context) ?: return null
        return try {
            FirebaseAuth.getInstance(fbApp)
        } catch (_: Throwable) {
            null
        }
    }

    fun firestore(context: Context): FirebaseFirestore? {
        val fbApp = app(context) ?: return null
        return try {
            val dbId = context.applicationContext.getString(R.string.wp_firebase_db_id).trim()
            if (dbId.isNotBlank()) FirebaseFirestore.getInstance(fbApp, dbId) else FirebaseFirestore.getInstance(fbApp)
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Registers the device FCM token and syncs it to `/fcmTokens/{uid}`.
 * Gracefully keeps the token cached locally if updated `firestore.rules` aren't deployed yet.
 */
object FcmTokenManager {
    private const val TAG = "FcmTokenManager"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = AtomicBoolean(false)

    private val _status = MutableStateFlow("Initializing")
    val statusFlow: StateFlow<String> = _status.asStateFlow()

    fun refreshAndSync(context: Context, manual: Boolean = false) {
        val appCtx = context.applicationContext
        if (!inFlight.compareAndSet(false, true)) {
            return
        }
        if (manual) {
            _status.value = "Checking…"
        }
        scope.launch {
            try {
                AppSettingsStore.init(appCtx)
                AppSettingsStore.awaitLoaded()
                val fbApp = WatchPartyFirebase.app(appCtx) ?: run {
                    _status.value = "Firebase unavailable"
                    return@launch
                }
                val messaging = try {
                    fbApp.get(FirebaseMessaging::class.java)
                } catch (_: Throwable) {
                    FirebaseMessaging.getInstance()
                }
                var lastErr: Throwable? = null
                var token = ""
                for (attempt in 0 until 2) {
                    try {
                        token = messaging.token.await()?.trim().orEmpty()
                        if (token.length >= 20) break
                    } catch (t: Throwable) {
                        lastErr = t
                        if (attempt == 0) delay(1_500L)
                    }
                }
                if (token.length < 20) {
                    val cached = AppSettingsStore.fcmTokenFlow.value.trim()
                    if (cached.length >= 20) {
                        syncTokenToFirestore(appCtx, cached)
                    } else {
                        val raw = (lastErr?.message ?: lastErr?.javaClass?.simpleName ?: "No token")
                            .substringAfterLast(':')
                            .trim()
                            .take(24)
                            .ifBlank { "Error" }
                        _status.value = "Retry ($raw)"
                    }
                    lastErr?.let { Log.w(TAG, "FCM token fetch skipped: ${it.message}") }
                    return@launch
                }
                AppSettingsStore.setFcmToken(appCtx, token)
                syncTokenToFirestore(appCtx, token)
            } catch (t: Throwable) {
                Log.w(TAG, "FCM token fetch skipped: ${t.message}")
                val cached = AppSettingsStore.fcmTokenFlow.value.trim()
                _status.value = if (cached.length >= 20) {
                    "Cached (offline)"
                } else {
                    val raw = (t.message ?: t.javaClass.simpleName).trim().take(24).ifBlank { "Error" }
                    "Retry ($raw)"
                }
            } finally {
                inFlight.set(false)
            }
        }
    }

    fun onNewToken(context: Context, token: String) {
        val appCtx = context.applicationContext
        val clean = token.trim()
        if (clean.length < 20) return
        AppSettingsStore.setFcmToken(appCtx, clean)
        scope.launch {
            syncTokenToFirestore(appCtx, clean)
        }
    }

    private suspend fun syncTokenToFirestore(appCtx: Context, token: String) {
        val uid = WatchPartyFirebase.auth(appCtx)?.currentUser?.uid
        if (uid.isNullOrBlank()) {
            _status.value = "Token ready (sign in)"
            return
        }
        val db = WatchPartyFirebase.firestore(appCtx) ?: run {
            _status.value = "Token ready"
            return
        }
        val verCode = try {
            val pi = appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
            PackageInfoCompat.getLongVersionCode(pi).toInt().coerceIn(1, 1_000_000)
        } catch (_: Throwable) {
            1
        }
        try {
            db.collection("fcmTokens").document(uid).set(
                hashMapOf<String, Any>(
                    "uid" to uid,
                    "token" to token.take(4096),
                    "platform" to "android",
                    "appVersionCode" to verCode,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
            _status.value = "Synced"
        } catch (t: Throwable) {
            val msg = t.message.orEmpty()
            _status.value = if (msg.contains("PERMISSION_DENIED", ignoreCase = true)) {
                "Token ready (deploy rules)"
            } else {
                "Token cached"
            }
            Log.w(TAG, "FCM token Firestore sync skipped: $msg")
        }
    }
}
