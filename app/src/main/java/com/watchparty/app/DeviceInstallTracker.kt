package com.watchparty.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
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

data class InstalledDeviceInfo(
    val installId: String,
    val uid: String,
    val email: String,
    val displayName: String,
    val deviceModel: String,
    val androidVersion: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val lastSeenMs: Long,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val callStatus: String = "",
)

data class InstalledDevicesState(
    val loading: Boolean = false,
    val devices: List<InstalledDeviceInfo> = emptyList(),
    val error: String? = null,
    val lastLoadedAtMs: Long = 0L,
)

class DeviceInstallTracker(private val appContext: Context) {

    companion object {
        private const val TAG = "WatchPartyDeviceTrack"
        private const val COLLECTION = "deviceInstalls"
        private const val CHECKIN_MIN_INTERVAL_MS = 75_000L
        const val ONLINE_WINDOW_MS = 5 * 60_000L
        const val MAX_ADMIN_LIST_LIMIT = 100L
        private val SEMVER_REGEX = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([\\-+][a-zA-Z0-9.]+)?$")

        private fun readAppVersionStatic(appContext: Context): Pair<Int, String> {
            return try {
                val pm = appContext.packageManager
                val pkg = appContext.packageName
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode
                }.coerceIn(1, 1_000_000)
                val rawName = info.versionName?.trim().orEmpty()
                val safeName = if (SEMVER_REGEX.matches(rawName)) rawName.take(32) else "0.0.1"
                code to safeName
            } catch (_: Throwable) {
                1 to "0.0.1"
            }
        }

        private fun buildDeviceModelLabelStatic(): String {
            val mfg = Build.MANUFACTURER?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            val combined = when {
                mfg.isBlank() && model.isBlank() -> "Android Device"
                mfg.isBlank() -> model
                model.isBlank() -> mfg
                model.startsWith(mfg, ignoreCase = true) -> model
                else -> "$mfg $model"
            }
            return combined
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                .take(80)
                .ifBlank { "Android Device" }
        }

        private fun buildAndroidVersionLabelStatic(): String {
            val rel = Build.VERSION.RELEASE?.trim().orEmpty().ifBlank { "?" }
            return "Android $rel (SDK ${Build.VERSION.SDK_INT})".take(32)
        }

        /** Reads battery % (0..100, or -1 if unavailable) and charging state without extra permissions. */
        private fun readBatterySnapshotStatic(appContext: Context): Pair<Int, Boolean> {
            return try {
                val sticky = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                val stickyPct = if (level >= 0 && scale > 0) {
                    ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
                } else {
                    -1
                }
                val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL ||
                    plugged != 0
                val finalPct = if (stickyPct in 0..100) {
                    stickyPct
                } else {
                    val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                    val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    if (cap in 0..100) cap else -1
                }
                finalPct to charging
            } catch (_: Throwable) {
                -1 to false
            }
        }

        /** Generic busy state from AudioManager only (no third-party app names or extra permissions). */
        private fun readCallStatusStatic(appContext: Context): String {
            if (!AppSettingsStore.shareCallStatusEnabledFlow.value) return ""
            return try {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "idle"
                when (am.mode) {
                    AudioManager.MODE_IN_CALL,
                    AudioManager.MODE_RINGTONE,
                    -> "sim"
                    AudioManager.MODE_IN_COMMUNICATION -> {
                        if (com.watchparty.app.core.voice.AdminLiveTalkManager.state.value.active) {
                            "idle"
                        } else {
                            "voip"
                        }
                    }
                    else -> "idle"
                }
            } catch (_: Throwable) {
                "idle"
            }
        }

        @SuppressLint("HardwareIds")
        private suspend fun resolveStableDeviceKeyStatic(appContext: Context): String {
            val rawAndroidId = runCatching {
                Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull().orEmpty()
                .replace(Regex("[^a-zA-Z0-9_\\-]"), "")
                .take(20)
            if (rawAndroidId.length >= 8 && rawAndroidId != "9774d56d682e549c") {
                return rawAndroidId
            }
            return AppSettingsStore.getOrCreateInstallId(appContext)
                .replace(Regex("[^a-zA-Z0-9_\\-]"), "")
                .take(20)
                .ifBlank { "device" }
        }

        suspend fun checkInNow(
            appContext: Context,
            firestore: FirebaseFirestore,
            auth: FirebaseAuth,
            displayNameOverride: String = "",
            force: Boolean = false,
        ): Boolean {
            val user = auth.currentUser ?: return false
            val email = user.email?.trim()?.lowercase().orEmpty()
            if (email.isBlank() || user.uid.isBlank()) return false
            return try {
                AppSettingsStore.awaitLoaded()
                val (verCode, verName) = readAppVersionStatic(appContext)
                val safeName = displayNameOverride.trim()
                    .ifBlank { AppSettingsStore.getSavedName(appContext).trim() }
                    .ifBlank { user.displayName?.trim().orEmpty() }
                    .ifBlank { email.substringBefore("@") }
                    .take(48)
                    .ifBlank { "User" }
                val deviceModel = buildDeviceModelLabelStatic()
                val androidVer = buildAndroidVersionLabelStatic()
                val (batteryPct, isCharging) = readBatterySnapshotStatic(appContext)
                val callStatus = readCallStatusStatic(appContext)
                val now = ServerClock.nowMs()
                val localNow = System.currentTimeMillis()
                // Keep battery out of sig so it rides along on existing check-ins with zero extra writes.
                val sig = "${user.uid}|$verCode|$verName|$safeName"

                if (!force) {
                    val (lastMs, lastSig) = AppSettingsStore.getLastCheckin(appContext)
                    if (lastSig == sig && (localNow - lastMs) in 0 until CHECKIN_MIN_INTERVAL_MS) {
                        return true
                    }
                }

                val deviceKey = resolveStableDeviceKeyStatic(appContext)
                val uidClean = user.uid
                    .replace(Regex("[^a-zA-Z0-9_\\-]"), "")
                    .take(40)
                    .ifBlank { "u" }
                val docId = "${uidClean}_${deviceKey}".take(64)
                val docRef = firestore.collection(COLLECTION).document(docId)

                val baseCreatePayload = hashMapOf<String, Any>(
                    "installId" to docId,
                    "uid" to user.uid,
                    "email" to email,
                    "displayName" to safeName,
                    "deviceModel" to deviceModel,
                    "androidVersion" to androidVer,
                    "appVersionName" to verName,
                    "appVersionCode" to verCode,
                    "lastSeenMs" to now,
                    "firstSeenAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                val baseUpdatePayload = hashMapOf<String, Any>(
                    "displayName" to safeName,
                    "deviceModel" to deviceModel,
                    "androidVersion" to androidVer,
                    "appVersionName" to verName,
                    "appVersionCode" to verCode,
                    "lastSeenMs" to now,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                val createPayload = HashMap(baseCreatePayload)
                val updatePayload = HashMap(baseUpdatePayload)
                val hasBatteryFields = batteryPct in 0..100
                if (hasBatteryFields) {
                    createPayload["batteryPercent"] = batteryPct
                    createPayload["isCharging"] = isCharging
                    updatePayload["batteryPercent"] = batteryPct
                    updatePayload["isCharging"] = isCharging
                }
                val hasOptionalTelemetry = hasBatteryFields || callStatus.isNotEmpty()
                if (callStatus.isNotEmpty()) {
                    createPayload["callStatus"] = callStatus
                    updatePayload["callStatus"] = callStatus
                } else {
                    updatePayload["callStatus"] = FieldValue.delete()
                }

                // Always try update() first: avoids an unnecessary pre-read and prevents
                // stale offline cache from misreporting an existing document as missing
                // (which would violate firstSeenAt immutability on set()).
                try {
                    docRef.update(updatePayload).await()
                } catch (fe: FirebaseFirestoreException) {
                    if (
                        fe.code == FirebaseFirestoreException.Code.NOT_FOUND ||
                        fe.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
                    ) {
                        try {
                            docRef.set(createPayload).await()
                        } catch (setErr: FirebaseFirestoreException) {
                            if (hasOptionalTelemetry && setErr.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                                // Live Firestore rules may not allow optional telemetry fields yet: keep check-ins alive.
                                Log.w(TAG, "Optional telemetry rejected by rules; retrying check-in without them")
                                try {
                                    docRef.update(baseUpdatePayload).await()
                                } catch (retryErr: FirebaseFirestoreException) {
                                    if (retryErr.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                                        docRef.set(baseCreatePayload).await()
                                    } else {
                                        throw retryErr
                                    }
                                }
                            } else {
                                throw setErr
                            }
                        }
                    } else {
                        throw fe
                    }
                }
                AppSettingsStore.recordCheckin(appContext, localNow, sig)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "checkInNow failed: ${t.message}")
                false
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var adminListener: ListenerRegistration? = null
    private var listeningUid: String? = null

    private val _state = MutableStateFlow(InstalledDevicesState())
    val state: StateFlow<InstalledDevicesState> = _state.asStateFlow()

    private fun parseDevices(snap: QuerySnapshot): List<InstalledDeviceInfo> {
        return snap.documents.mapNotNull { doc ->
            val id = doc.getString("installId")?.takeIf { it.isNotBlank() } ?: doc.id
            val uid = doc.getString("uid").orEmpty()
            val email = doc.getString("email").orEmpty()
            val name = doc.getString("displayName")?.takeIf { it.isNotBlank() } ?: "User"
            val model = doc.getString("deviceModel")?.takeIf { it.isNotBlank() } ?: "Android Device"
            val os = doc.getString("androidVersion")?.takeIf { it.isNotBlank() } ?: "Android"
            val verName = doc.getString("appVersionName")?.takeIf { it.isNotBlank() } ?: "?"
            val verCode = (doc.getLong("appVersionCode") ?: 0L).toInt()
            val serverUpdatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
            val rawLastSeen = doc.getLong("lastSeenMs") ?: 0L
            val lastSeen = if (serverUpdatedMs > 0L) serverUpdatedMs else rawLastSeen
            val batteryPct = doc.getLong("batteryPercent")?.toInt()?.takeIf { it in 0..100 } ?: -1
            val isCharging = doc.getBoolean("isCharging") ?: false
            val rawCallStatus = doc.getString("callStatus")?.trim()?.lowercase().orEmpty()
            val callStatus = if (rawCallStatus == "sim" || rawCallStatus == "voip" || rawCallStatus == "idle") rawCallStatus else ""
            InstalledDeviceInfo(
                installId = id,
                uid = uid,
                email = email,
                displayName = name,
                deviceModel = model,
                androidVersion = os,
                appVersionName = verName,
                appVersionCode = verCode,
                lastSeenMs = lastSeen,
                batteryPercent = batteryPct,
                isCharging = isCharging,
                callStatus = callStatus,
            )
        }
    }

    /**
     * Registers or refreshes this phone's install record in `/deviceInstalls/{installId}`.
     * Throttled to at most once every 2 minutes unless `force = true` or version/name/account changed.
     */
    fun registerDeviceIfNeeded(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        displayNameOverride: String = "",
        force: Boolean = false,
    ) {
        if (firestore == null || auth == null || auth.currentUser == null) return
        scope.launch {
            checkInNow(
                appContext = appContext,
                firestore = firestore,
                auth = auth,
                displayNameOverride = displayNameOverride,
                force = force,
            )
        }
    }

    fun startAdminListening(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        val user = auth?.currentUser
        if (firestore == null || auth == null || user == null) return
        if (adminListener != null && listeningUid == user.uid) return
        stopAdminListening()
        listeningUid = user.uid
        try {
            adminListener = firestore.collection(COLLECTION)
                .orderBy("lastSeenMs", Query.Direction.DESCENDING)
                .limit(MAX_ADMIN_LIST_LIMIT)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        logFirestoreError(auth, err, FirestoreOperationType.LIST, COLLECTION)
                        return@addSnapshotListener
                    }
                    if (snap == null) return@addSnapshotListener
                    val list = parseDevices(snap)
                    _state.value = InstalledDevicesState(
                        loading = false,
                        devices = list,
                        error = null,
                        lastLoadedAtMs = ServerClock.nowMs(),
                    )
                }
        } catch (t: Throwable) {
            Log.w(TAG, "Admin device live listener skipped: ${t.message}")
        }
    }

    fun stopAdminListening() {
        try {
            adminListener?.remove()
        } catch (_: Throwable) {
        }
        adminListener = null
        listeningUid = null
    }

    /** Admin-only bounded one-time query to inspect all installed devices. */
    fun loadInstalledDevices(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        if (firestore == null || auth == null || auth.currentUser == null) {
            _state.value = _state.value.copy(loading = false, error = "Please sign in with Google first.")
            return
        }
        _state.value = _state.value.copy(loading = true, error = null)
        scope.launch {
            try {
                val query = firestore.collection(COLLECTION)
                    .orderBy("lastSeenMs", Query.Direction.DESCENDING)
                    .limit(MAX_ADMIN_LIST_LIMIT)
                val snap = try {
                    query.get(Source.SERVER).await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    query.get().await()
                }
                val list = parseDevices(snap)
                _state.value = InstalledDevicesState(
                    loading = false,
                    devices = list,
                    error = null,
                    lastLoadedAtMs = ServerClock.nowMs(),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.LIST, COLLECTION)
                _state.value = _state.value.copy(
                    loading = false,
                    error = "Couldn't load devices: ${t.message?.take(90) ?: "error"}",
                )
            }
        }
    }

    /** Admin-only removal of an old/uninstalled device record. */
    fun removeDeviceRecord(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        installId: String,
    ) {
        if (firestore == null || auth == null || installId.isBlank()) return
        scope.launch {
            try {
                firestore.collection(COLLECTION).document(installId).delete().await()
                _state.value = _state.value.copy(
                    devices = _state.value.devices.filterNot { it.installId == installId },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logFirestoreError(auth, t, FirestoreOperationType.DELETE, "$COLLECTION/$installId")
            }
        }
    }

    /** Admin-only 1-tap cleanup of older duplicate records sharing the same (uid, deviceModel). */
    fun removeDuplicateDeviceRecords(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        onDone: (Int, String?) -> Unit = { _, _ -> },
    ) {
        if (firestore == null || auth == null) {
            onDone(0, "Sign in required.")
            return
        }
        val current = _state.value.devices
        if (current.size <= 1) {
            onDone(0, null)
            return
        }
        val keepIds = current
            .groupBy { "${it.uid.lowercase()}|${it.deviceModel.lowercase()}" }
            .values
            .mapNotNull { group -> group.maxByOrNull { it.lastSeenMs }?.installId }
            .toSet()
        val staleIds = current.map { it.installId }.filterNot { it in keepIds }
        if (staleIds.isEmpty()) {
            onDone(0, null)
            return
        }
        scope.launch {
            val removed = mutableSetOf<String>()
            var lastErr: String? = null
            for (id in staleIds) {
                try {
                    firestore.collection(COLLECTION).document(id).delete().await()
                    removed.add(id)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    lastErr = t.message?.take(80)
                    logFirestoreError(auth, t, FirestoreOperationType.DELETE, "$COLLECTION/$id")
                }
            }
            if (removed.isNotEmpty()) {
                _state.value = _state.value.copy(
                    devices = _state.value.devices.filterNot { it.installId in removed },
                )
            }
            withContext(Dispatchers.Main) {
                onDone(removed.size, if (removed.isEmpty()) lastErr else null)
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
        stopAdminListening()
        scope.cancel()
    }
}
