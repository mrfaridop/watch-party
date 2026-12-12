package com.watchparty.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

data class AppReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val downloadPageUrl: String,
    val releaseNotes: String,
    val apkSizeBytes: Long = 0L,
)

data class AppUpdateState(
    val currentVersionCode: Int,
    val currentVersionName: String,
    val latestRelease: AppReleaseInfo? = null,
    val updateAvailable: Boolean = false,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadedApkPath: String? = null,
    val needsInstallPermission: Boolean = false,
    val isAdmin: Boolean = false,
    val publishing: Boolean = false,
    val statusMessage: String? = null,
    val error: String? = null,
    val defaultApkUrl: String = "",
    val defaultDownloadPageUrl: String = "",
    val defaultReleaseNotes: String = "",
)

class AppUpdateManager(private val appContext: Context) {

    companion object {
        private const val TAG = "WatchPartyUpdate"
        private const val ADMIN_EMAIL = "mrfaridop@gmail.com"
        private const val MAX_REDIRECTS = 5
        private const val MIN_VALID_APK_BYTES = 500_000L
        private const val MAX_APK_BYTES = 250_000_000L
        private const val RESUME_CHECK_MIN_INTERVAL_MS = 90_000L
        private val SEMVER_REGEX = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([\\-+][a-zA-Z0-9.]+)?$")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var latestReleaseListener: ListenerRegistration? = null
    private var observingUid: String? = null
    private val downloadGen = AtomicLong(0L)
    private var autoPublishedVersionCode: Int = 0
    @Volatile
    private var autoDownloadAttemptedVersionCode: Int = 0
    @Volatile
    private var activeDownloadVersionCode: Int = 0
    @Volatile
    private var pendingAutoInstallOnComplete: Boolean = false
    @Volatile
    private var lastUpdateCheckAtMs: Long = 0L

    private val currentVersionCode: Int
    private val currentVersionName: String
    private val updateBaseUrl: String
    private val builtInReleaseNotes: String

    init {
        val pkgInfo = try {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        } catch (_: Throwable) {
            null
        }
        currentVersionCode = pkgInfo?.let { PackageInfoCompat.getLongVersionCode(it).toInt() } ?: 1
        currentVersionName = pkgInfo?.versionName?.takeIf { it.isNotBlank() } ?: "0.1.0"
        updateBaseUrl = resStr(R.string.wp_update_base_url).trimEnd('/')
        builtInReleaseNotes = resStr(R.string.wp_release_notes)
    }

    private val defaultApkUrl: String = resStr(R.string.wp_default_apk_url).ifBlank {
        if (updateBaseUrl.startsWith("https://")) "$updateBaseUrl/WatchParty.apk" else ""
    }
    private val defaultDownloadPageUrl: String = resStr(R.string.wp_default_download_page_url).ifBlank {
        defaultApkUrl.ifBlank {
            if (updateBaseUrl.startsWith("https://")) "$updateBaseUrl/" else ""
        }
    }

    private val _state = MutableStateFlow(
        AppUpdateState(
            currentVersionCode = currentVersionCode,
            currentVersionName = currentVersionName,
            defaultApkUrl = defaultApkUrl,
            defaultDownloadPageUrl = defaultDownloadPageUrl,
            defaultReleaseNotes = builtInReleaseNotes,
        ),
    )
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private fun resStr(id: Int): String = try {
        appContext.getString(id).trim()
    } catch (_: Throwable) {
        ""
    }

    private fun updatesDir(): File = File(appContext.cacheDir, "updates").apply { mkdirs() }

    private fun apkFileFor(release: AppReleaseInfo): File {
        val safeVer = release.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(updatesDir(), "WatchParty-v$safeVer-b${release.versionCode}.apk")
    }

    private fun isValidApkFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < MIN_VALID_APK_BYTES) return false
        return try {
            file.inputStream().use { ins ->
                val magic = ByteArray(4)
                val read = ins.read(magic)
                read == 4 &&
                    magic[0] == 0x50.toByte() &&
                    magic[1] == 0x4B.toByte() &&
                    magic[2] == 0x03.toByte() &&
                    magic[3] == 0x04.toByte()
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun cleanupOldApks(keepFile: File? = null) {
        try {
            updatesDir().listFiles()?.forEach { f ->
                if (keepFile == null || f.absolutePath != keepFile.absolutePath) {
                    f.delete()
                }
            }
        } catch (_: Throwable) {
        }
    }

    private suspend fun resolveIsAdmin(
        firestore: FirebaseFirestore?,
        user: com.google.firebase.auth.FirebaseUser?,
    ): Boolean {
        if (user == null || !user.isEmailVerified) return false
        val email = user.email?.trim()?.lowercase().orEmpty()
        if (email == ADMIN_EMAIL) return true
        if (firestore == null || user.uid.isBlank()) return false
        return try {
            val blocked = try {
                firestore.collection("blockedUsers").document(user.uid).get().await().exists()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (blocked) return false
            firestore.collection("admins").document(user.uid).get().await().exists()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    fun clearSession() {
        checkJob?.cancel()
        latestReleaseListener?.remove()
        latestReleaseListener = null
        observingUid = null
        autoPublishedVersionCode = 0
        _state.update {
            it.copy(
                isAdmin = false,
                checking = false,
                publishing = false,
            )
        }
    }

    fun checkForUpdatesIfStale(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastUpdateCheckAtMs < RESUME_CHECK_MIN_INTERVAL_MS) return
        if (_state.value.checking || _state.value.downloading) return
        checkForUpdates(firestore = firestore, auth = auth, manual = false)
    }

    private fun ensureRealtimeReleaseListener(
        firestore: FirebaseFirestore?,
        user: com.google.firebase.auth.FirebaseUser?,
    ) {
        if (firestore == null || user == null) {
            latestReleaseListener?.remove()
            latestReleaseListener = null
            observingUid = null
            return
        }
        if (latestReleaseListener != null && observingUid == user.uid) return
        latestReleaseListener?.remove()
        observingUid = user.uid
        try {
            latestReleaseListener = firestore.collection("appConfig")
                .document("latestRelease")
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
                    val rel = parseReleaseSnapshot(snap) ?: return@addSnapshotListener
                    val best = pickBestRelease(_state.value.latestRelease, rel) ?: rel
                    val available = best.versionCode > currentVersionCode
                    val existingApk = if (available) {
                        val candidate = apkFileFor(best)
                        if (isValidApkFile(candidate)) candidate.absolutePath else null
                    } else {
                        null
                    }
                    _state.update {
                        it.copy(
                            latestRelease = best,
                            updateAvailable = available,
                            downloadedApkPath = existingApk ?: it.downloadedApkPath?.takeIf { path ->
                                available && path == apkFileFor(best).absolutePath && isValidApkFile(File(path))
                            },
                        )
                    }
                    if (available && existingApk == null) {
                        maybeStartAutoDownload(best)
                    }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "Realtime update listener failed: ${t.message}")
        }
    }

    fun checkForUpdates(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        manual: Boolean = false,
        onChecked: ((updateAvailable: Boolean, message: String) -> Unit)? = null,
    ) {
        lastUpdateCheckAtMs = System.currentTimeMillis()
        if (manual) {
            autoDownloadAttemptedVersionCode = 0
        }
        checkJob?.cancel()
        checkJob = scope.launch {
            val user = auth?.currentUser
            ensureRealtimeReleaseListener(firestore, user)
            val userEmail = user?.email?.trim()?.lowercase().orEmpty()
            var admin = user != null && user.isEmailVerified && userEmail == ADMIN_EMAIL

            _state.update {
                it.copy(
                    checking = true,
                    isAdmin = admin || (user != null && it.isAdmin),
                    error = if (manual) null else it.error,
                    statusMessage = if (manual) null else it.statusMessage,
                )
            }

            try {
                if (!admin && user != null) {
                    admin = resolveIsAdmin(firestore, user)
                    _state.update { it.copy(isAdmin = admin) }
                }

                val httpRelease = if (updateBaseUrl.startsWith("https://")) {
                    fetchReleaseFromHttp("$updateBaseUrl/version.json")
                } else {
                    null
                }

                var firestoreReadOk = false
                var firestoreRelease: AppReleaseInfo? = null
                if (firestore != null && user != null) {
                    val (ok, rel) = fetchReleaseFromFirestore(firestore)
                    firestoreReadOk = ok
                    firestoreRelease = rel
                }

                // When an admin installs and opens a newer release build, automatically sync
                // appConfig/latestRelease in Firestore (only when Firestore read succeeded).
                if (admin && user != null && firestore != null && firestoreReadOk && defaultApkUrl.startsWith("https://")) {
                    val remoteCode = firestoreRelease?.versionCode ?: 0
                    val remoteApkUrl = firestoreRelease?.apkUrl.orEmpty()
                    val needsAutoSync = currentVersionCode > remoteCode ||
                        (currentVersionCode == remoteCode && remoteApkUrl != defaultApkUrl)
                    if (needsAutoSync && autoPublishedVersionCode != currentVersionCode) {
                        val published = publishReleaseInternal(
                            firestore = firestore,
                            uid = user.uid,
                            versionCode = currentVersionCode,
                            versionName = currentVersionName,
                            apkUrl = defaultApkUrl,
                            downloadPageUrl = defaultDownloadPageUrl,
                            releaseNotes = builtInReleaseNotes,
                            apkSizeBytes = 0L,
                        )
                        if (published != null) {
                            autoPublishedVersionCode = currentVersionCode
                            firestoreRelease = published
                        }
                    }
                }

                val best = pickBestRelease(httpRelease, firestoreRelease)
                val available = best != null && best.versionCode > currentVersionCode
                val existingApk = if (available && best != null) {
                    val candidate = apkFileFor(best)
                    if (isValidApkFile(candidate)) candidate.absolutePath else null
                } else {
                    null
                }

                _state.update {
                    it.copy(
                        latestRelease = best,
                        updateAvailable = available,
                        checking = false,
                        isAdmin = admin,
                        downloadedApkPath = existingApk ?: it.downloadedApkPath?.takeIf { path ->
                            available && best != null && path == apkFileFor(best).absolutePath && isValidApkFile(File(path))
                        },
                        error = null,
                    )
                }

                if (available && best != null && existingApk == null) {
                    maybeStartAutoDownload(best)
                }

                if (onChecked != null) {
                    val msg = if (available && best != null) {
                        if (existingApk != null) {
                            "Update v${best.versionName} ready hai — Install dabao!"
                        } else {
                            "Naya update v${best.versionName} auto-download ho raha hai!"
                        }
                    } else {
                        "App up to date hai (v$currentVersionName)"
                    }
                    withContext(Dispatchers.Main) {
                        onChecked(available, msg)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Update check failed: ${t.message}")
                _state.update {
                    it.copy(
                        checking = false,
                        isAdmin = admin,
                        error = if (manual) "Update check nahi ho paya. Internet check karo." else it.error,
                    )
                }
                if (onChecked != null) {
                    withContext(Dispatchers.Main) {
                        onChecked(false, "Update check nahi ho paya")
                    }
                }
            }
        }
    }

    private fun pickBestRelease(
        httpRelease: AppReleaseInfo?,
        firestoreRelease: AppReleaseInfo?,
    ): AppReleaseInfo? {
        if (httpRelease == null) return firestoreRelease
        if (firestoreRelease == null) return httpRelease
        return when {
            firestoreRelease.versionCode > httpRelease.versionCode -> firestoreRelease
            httpRelease.versionCode > firestoreRelease.versionCode -> httpRelease
            else -> firestoreRelease
        }
    }

    private fun fetchReleaseFromHttp(urlStr: String): AppReleaseInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "WatchParty-Android/$currentVersionName")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val contentType = conn.contentType.orEmpty().lowercase()
            if (contentType.contains("text/html")) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(2048)
                var total = 0
                while (total < 65_536) {
                    val n = reader.read(buf, 0, minOf(buf.size, 65_536 - total))
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                    total += n
                }
                sb.toString()
            }
            val trimmed = body.trim()
            if (!trimmed.startsWith("{")) return null
            val json = JSONObject(trimmed)
            val versionCode = json.optInt("versionCode", 0)
            val versionName = json.optString("versionName", "").trim()
            val apkUrl = json.optString("apkUrl", "").trim()
            val downloadPageUrl = json.optString("downloadPageUrl", "").trim()
            val releaseNotes = json.optString("releaseNotes", "").trim()
            val apkSizeBytes = json.optLong("apkSizeBytes", 0L).coerceAtLeast(0L)
            if (versionCode <= 0 || versionName.isBlank() || !apkUrl.startsWith("https://")) {
                return null
            }
            AppReleaseInfo(
                versionCode = versionCode,
                versionName = versionName.take(32),
                apkUrl = apkUrl.take(512),
                downloadPageUrl = downloadPageUrl.take(512).takeIf { it.startsWith("https://") }.orEmpty(),
                releaseNotes = releaseNotes.take(600),
                apkSizeBytes = apkSizeBytes,
            )
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseReleaseSnapshot(snap: DocumentSnapshot): AppReleaseInfo? {
        if (!snap.exists()) return null
        val versionCode = (snap.getLong("versionCode") ?: 0L).toInt()
        val versionName = snap.getString("versionName")?.trim().orEmpty()
        val apkUrl = snap.getString("apkUrl")?.trim().orEmpty()
        val downloadPageUrl = snap.getString("downloadPageUrl")?.trim().orEmpty()
        val releaseNotes = snap.getString("releaseNotes")?.trim().orEmpty()
        val apkSizeBytes = (snap.getLong("apkSizeBytes") ?: 0L).coerceAtLeast(0L)
        if (versionCode <= 0 || versionName.isBlank() || !apkUrl.startsWith("https://")) {
            return null
        }
        return AppReleaseInfo(
            versionCode = versionCode,
            versionName = versionName.take(32),
            apkUrl = apkUrl.take(512),
            downloadPageUrl = downloadPageUrl.take(512).takeIf { it.startsWith("https://") }.orEmpty(),
            releaseNotes = releaseNotes.take(600),
            apkSizeBytes = apkSizeBytes,
        )
    }

    private suspend fun fetchReleaseFromFirestore(firestore: FirebaseFirestore): Pair<Boolean, AppReleaseInfo?> {
        return try {
            val snap = firestore.collection("appConfig").document("latestRelease").get().await()
            if (!snap.exists()) return true to null
            true to parseReleaseSnapshot(snap)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Firestore appConfig/latestRelease read failed: ${t.message}")
            false to null
        }
    }

    private suspend fun publishReleaseInternal(
        firestore: FirebaseFirestore,
        uid: String,
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        downloadPageUrl: String,
        releaseNotes: String,
        apkSizeBytes: Long,
    ): AppReleaseInfo? {
        val cleanVer = versionName.trim().take(32)
        val cleanApk = apkUrl.trim().take(512)
        val cleanPage = downloadPageUrl.trim().take(512)
        val cleanNotes = releaseNotes.trim().take(600)
        if (versionCode !in 1..1_000_000 || !SEMVER_REGEX.matches(cleanVer) || !cleanApk.startsWith("https://")) {
            return null
        }
        if (cleanPage.isNotEmpty() && !cleanPage.startsWith("https://")) {
            return null
        }
        val payload = hashMapOf<String, Any>(
            "versionCode" to versionCode,
            "versionName" to cleanVer,
            "apkUrl" to cleanApk,
            "downloadPageUrl" to cleanPage,
            "releaseNotes" to cleanNotes,
            "apkSizeBytes" to apkSizeBytes.coerceIn(0L, 500_000_000L),
            "publishedByUid" to uid,
            "updatedAt" to FieldValue.serverTimestamp(),
        )
        return try {
            firestore.collection("appConfig").document("latestRelease").set(payload).await()
            AppReleaseInfo(
                versionCode = versionCode,
                versionName = cleanVer,
                apkUrl = cleanApk,
                downloadPageUrl = cleanPage,
                releaseNotes = cleanNotes,
                apkSizeBytes = apkSizeBytes.coerceIn(0L, 500_000_000L),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to publish release metadata: ${t.message}")
            null
        }
    }

    fun publishRelease(
        firestore: FirebaseFirestore?,
        auth: FirebaseAuth?,
        versionCode: Int,
        versionName: String,
        apkUrl: String,
        downloadPageUrl: String,
        releaseNotes: String,
        onDone: (String?) -> Unit,
    ) {
        val user = auth?.currentUser
        if (firestore == null || user == null || !user.isEmailVerified) {
            onDone("Sirf app admin hi update publish kar sakta hai.")
            return
        }
        val cleanVer = versionName.trim()
        val cleanApk = apkUrl.trim()
        val cleanPage = downloadPageUrl.trim()
        if (versionCode !in 1..1_000_000) {
            onDone("Build number 1 se upar hona chahiye.")
            return
        }
        if (!SEMVER_REGEX.matches(cleanVer)) {
            onDone("Version format galat hai (e.g. 0.3.42).")
            return
        }
        if (!cleanApk.startsWith("https://")) {
            onDone("APK URL https:// se start hona chahiye.")
            return
        }
        if (cleanPage.isNotEmpty() && !cleanPage.startsWith("https://")) {
            onDone("Download page URL https:// se start hona chahiye.")
            return
        }

        _state.update { it.copy(publishing = true, error = null) }
        scope.launch {
            if (!resolveIsAdmin(firestore, user)) {
                _state.update { it.copy(publishing = false, isAdmin = false) }
                withContext(Dispatchers.Main) {
                    onDone("Sirf app admin hi update publish kar sakta hai.")
                }
                return@launch
            }
            val saved = publishReleaseInternal(
                firestore = firestore,
                uid = user.uid,
                versionCode = versionCode,
                versionName = cleanVer,
                apkUrl = cleanApk,
                downloadPageUrl = cleanPage,
                releaseNotes = releaseNotes,
                apkSizeBytes = 0L,
            )
            _state.update {
                if (saved != null) {
                    it.copy(
                        publishing = false,
                        latestRelease = saved,
                        updateAvailable = saved.versionCode > currentVersionCode,
                        statusMessage = "v${saved.versionName} (Build ${saved.versionCode}) publish ho gaya!",
                    )
                } else {
                    it.copy(
                        publishing = false,
                        error = "Update publish nahi ho paya. Internet check karo.",
                    )
                }
            }
            withContext(Dispatchers.Main) {
                onDone(if (saved != null) null else "Update publish nahi ho paya.")
            }
        }
    }

    private fun maybeStartAutoDownload(release: AppReleaseInfo) {
        if (release.versionCode <= currentVersionCode) return
        if (!release.apkUrl.startsWith("https://")) return
        val targetFile = apkFileFor(release)
        if (isValidApkFile(targetFile)) {
            _state.update {
                it.copy(
                    downloadedApkPath = targetFile.absolutePath,
                    downloading = false,
                    downloadProgress = 1f,
                    error = null,
                )
            }
            return
        }
        if (downloadJob?.isActive == true) return
        if (autoDownloadAttemptedVersionCode == release.versionCode) return
        autoDownloadAttemptedVersionCode = release.versionCode
        Log.i(TAG, "Auto-downloading Watch Party v${release.versionName} (Build ${release.versionCode})")
        startDownloadInternal(
            release = release,
            autoTriggerInstall = false,
            isAutoBackground = true,
        )
    }

    fun startDownloadAndInstall(context: Context, release: AppReleaseInfo) {
        val targetFile = apkFileFor(release)
        if (isValidApkFile(targetFile)) {
            _state.update {
                it.copy(
                    downloadedApkPath = targetFile.absolutePath,
                    downloading = false,
                    downloadProgress = 1f,
                    error = null,
                    statusMessage = "APK ready hai — install khul raha hai…",
                )
            }
            triggerApkInstall(appContext, targetFile)
            return
        }

        if (!release.apkUrl.startsWith("https://")) {
            openDownloadInBrowser(appContext, release)
            return
        }

        // If background auto-download is already downloading this exact version, attach install-on-complete
        // instead of restarting the download from 0%.
        if (downloadJob?.isActive == true && activeDownloadVersionCode == release.versionCode) {
            pendingAutoInstallOnComplete = true
            _state.update {
                it.copy(
                    error = null,
                    statusMessage = "Download chal raha hai — complete hote hi installer khul jayega…",
                )
            }
            return
        }

        startDownloadInternal(
            release = release,
            autoTriggerInstall = true,
            isAutoBackground = false,
        )
    }

    private fun startDownloadInternal(
        release: AppReleaseInfo,
        autoTriggerInstall: Boolean,
        isAutoBackground: Boolean,
    ) {
        val targetFile = apkFileFor(release)
        val prevJob = downloadJob
        val myGen = downloadGen.incrementAndGet()
        activeDownloadVersionCode = release.versionCode
        pendingAutoInstallOnComplete = autoTriggerInstall
        downloadJob = scope.launch {
            prevJob?.cancelAndJoin()
            _state.update {
                it.copy(
                    downloading = true,
                    downloadProgress = -1f,
                    downloadedBytes = 0L,
                    totalBytes = release.apkSizeBytes,
                    error = null,
                    statusMessage = if (isAutoBackground) {
                        "Naya update v${release.versionName} auto-download ho raha hai…"
                    } else {
                        "Download shuru ho raha hai…"
                    },
                    needsInstallPermission = false,
                )
            }

            val partFile = File(updatesDir(), "${targetFile.name}.part")
            var conn: HttpURLConnection? = null
            try {
                conn = openHttpsWithRedirects(release.apkUrl)
                val code = conn.responseCode
                val contentType = conn.contentType.orEmpty().lowercase()

                if (code != HttpURLConnection.HTTP_OK || contentType.contains("text/html")) {
                    // Server requires browser session (e.g. Google login / Drive page) -> open in browser cleanly
                    // only when user explicitly initiated the download.
                    partFile.delete()
                    val shouldOpenBrowser = !isAutoBackground || pendingAutoInstallOnComplete
                    _state.update {
                        it.copy(
                            downloading = false,
                            downloadProgress = 0f,
                            statusMessage = if (shouldOpenBrowser) "Browser me download page open ho raha hai…" else null,
                            error = null,
                        )
                    }
                    if (shouldOpenBrowser) {
                        withContext(Dispatchers.Main) {
                            openDownloadInBrowser(appContext, release)
                        }
                    }
                    return@launch
                }

                val expectedTotal = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
                if (expectedTotal > MAX_APK_BYTES) {
                    throw IllegalStateException("APK file size limit exceed ho gayi.")
                }

                var downloaded = 0L
                var headerChecked = false
                val headerBuf = ByteArray(4)
                var headerLen = 0
                var lastUiUpdateMs = 0L

                BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            if (!headerChecked) {
                                val take = minOf(read, 4 - headerLen)
                                System.arraycopy(buf, 0, headerBuf, headerLen, take)
                                headerLen += take
                                if (headerLen == 4) {
                                    headerChecked = true
                                    val isZip = headerBuf[0] == 0x50.toByte() &&
                                        headerBuf[1] == 0x4B.toByte() &&
                                        headerBuf[2] == 0x03.toByte() &&
                                        headerBuf[3] == 0x04.toByte()
                                    if (!isZip) {
                                        throw HtmlFallbackException("Downloaded stream is not an APK")
                                    }
                                }
                            }
                            output.write(buf, 0, read)
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) {
                                throw IllegalStateException("APK file size limit exceed ho gayi.")
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdateMs >= 140L) {
                                lastUiUpdateMs = now
                                val progress = if (expectedTotal > 0L) {
                                    (downloaded.toFloat() / expectedTotal.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    -1f
                                }
                                _state.update {
                                    it.copy(
                                        downloadProgress = progress,
                                        downloadedBytes = downloaded,
                                        totalBytes = expectedTotal,
                                        statusMessage = null,
                                    )
                                }
                            }
                        }
                        output.flush()
                    }
                }

                if (!headerChecked || downloaded < MIN_VALID_APK_BYTES) {
                    throw HtmlFallbackException("Downloaded file too small for APK")
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                cleanupOldApks(keepFile = targetFile)

                val shouldTriggerInstallNow = autoTriggerInstall || pendingAutoInstallOnComplete
                _state.update {
                    it.copy(
                        downloading = false,
                        downloadProgress = 1f,
                        downloadedBytes = downloaded,
                        totalBytes = downloaded,
                        downloadedApkPath = targetFile.absolutePath,
                        statusMessage = if (shouldTriggerInstallNow) {
                            "Download complete! Installer khul raha hai…"
                        } else {
                            "v${release.versionName} auto-download ho gaya — Install dabao!"
                        },
                        error = null,
                    )
                }

                if (shouldTriggerInstallNow) {
                    withContext(Dispatchers.Main) {
                        triggerApkInstall(appContext, targetFile)
                    }
                }
            } catch (_: HtmlFallbackException) {
                partFile.delete()
                val shouldOpenBrowser = !isAutoBackground || pendingAutoInstallOnComplete
                _state.update {
                    it.copy(
                        downloading = false,
                        downloadProgress = 0f,
                        statusMessage = if (shouldOpenBrowser) "Browser me direct download open ho raha hai…" else null,
                        error = null,
                    )
                }
                if (shouldOpenBrowser) {
                    withContext(Dispatchers.Main) {
                        openDownloadInBrowser(appContext, release)
                    }
                }
            } catch (ce: CancellationException) {
                partFile.delete()
                if (downloadGen.get() == myGen) {
                    _state.update {
                        it.copy(
                            downloading = false,
                            downloadProgress = 0f,
                            statusMessage = null,
                        )
                    }
                }
                throw ce
            } catch (t: Throwable) {
                partFile.delete()
                Log.e(TAG, "APK download failed", t)
                if (downloadGen.get() == myGen) {
                    val showError = !isAutoBackground || pendingAutoInstallOnComplete
                    _state.update {
                        it.copy(
                            downloading = false,
                            downloadProgress = 0f,
                            statusMessage = null,
                            error = if (showError) {
                                "Download fail hua. Neeche 'Open in Browser' se download kar sakte ho."
                            } else {
                                null
                            },
                        )
                    }
                }
            } finally {
                if (downloadGen.get() == myGen) {
                    activeDownloadVersionCode = 0
                    pendingAutoInstallOnComplete = false
                }
                conn?.disconnect()
            }
        }
    }

    private class HtmlFallbackException(msg: String) : Exception(msg)

    private fun openHttpsWithRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            if (!currentUrl.startsWith("https://")) {
                throw HtmlFallbackException("Non-HTTPS redirect")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 25_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/vnd.android.package-archive,*/*")
                setRequestProperty("User-Agent", "WatchParty-Android/$currentVersionName")
            }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location").orEmpty().trim()
                conn.disconnect()
                if (loc.isBlank()) throw HtmlFallbackException("Empty redirect")
                currentUrl = URL(URL(currentUrl), loc).toString()
                if (currentUrl.contains("accounts.google.com", ignoreCase = true)) {
                    throw HtmlFallbackException("Auth redirect")
                }
            } else {
                return conn
            }
        }
        throw HtmlFallbackException("Too many redirects")
    }

    fun cancelDownload() {
        val cancelledVer = _state.value.latestRelease?.versionCode ?: activeDownloadVersionCode
        if (cancelledVer > 0) {
            autoDownloadAttemptedVersionCode = cancelledVer
        }
        activeDownloadVersionCode = 0
        pendingAutoInstallOnComplete = false
        downloadGen.incrementAndGet()
        downloadJob?.cancel()
        downloadJob = null
        _state.update {
            it.copy(
                downloading = false,
                downloadProgress = 0f,
                statusMessage = null,
            )
        }
    }

    fun installDownloadedApk(context: Context) {
        val path = _state.value.downloadedApkPath ?: return
        val file = File(path)
        if (!isValidApkFile(file)) {
            _state.update {
                it.copy(
                    downloadedApkPath = null,
                    error = "Downloaded file expire ho gayi. Dobara download karo.",
                )
            }
            return
        }
        triggerApkInstall(context, file)
    }

    fun refreshInstallPermissionState(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && _state.value.needsInstallPermission) {
            val allowed = try {
                context.packageManager.canRequestPackageInstalls()
            } catch (_: Throwable) {
                false
            }
            if (allowed) {
                _state.update { it.copy(needsInstallPermission = false, statusMessage = "Permission mil gayi — ab 'Install now' dabao") }
            }
        }
    }

    private fun triggerApkInstall(context: Context, apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                _state.update {
                    it.copy(
                        needsInstallPermission = true,
                        statusMessage = "Pehle 'Install unknown apps' allow karo, fir wapas aakar Install dabao.",
                    )
                }
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                return
            }

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            _state.update { it.copy(needsInstallPermission = false) }
            context.startActivity(installIntent)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to launch APK installer", t)
            _state.update {
                it.copy(error = "Installer open nahi ho paya: ${t.message?.take(80) ?: "Browser se try karo"}")
            }
        }
    }

    fun openDownloadInBrowser(context: Context, release: AppReleaseInfo) {
        val url = release.downloadPageUrl.ifBlank { release.apkUrl }
        if (!url.startsWith("https://")) {
            _state.update { it.copy(error = "Valid download link nahi mila.") }
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Throwable) {
            _state.update { it.copy(error = "Browser open nahi ho paya.") }
        }
    }

    fun clearMessages() {
        _state.update { it.copy(error = null, statusMessage = null) }
    }

    fun close() {
        checkJob?.cancel()
        downloadJob?.cancel()
        latestReleaseListener?.remove()
        latestReleaseListener = null
        observingUid = null
        scope.cancel()
    }
}
