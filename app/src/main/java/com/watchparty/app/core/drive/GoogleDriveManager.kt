package com.watchparty.app.core.drive

import android.app.Activity
import android.net.Uri
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.OAuthCredential
import com.google.firebase.auth.OAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class DriveFilter(val label: String) {
    ALL("All"),
    MEDIA("Video & Audio"),
    FOLDERS("Folders"),
    RECENT("Recent"),
}

data class DriveBreadcrumb(
    val id: String,
    val name: String,
)

data class DriveFileItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val modifiedTime: String,
    val webViewLink: String,
    val shared: Boolean,
    val parents: List<String>,
) {
    val isFolder: Boolean
        get() = mimeType.equals(FOLDER_MIME_TYPE, ignoreCase = true)

    val isPlayableMedia: Boolean
        get() {
            if (isFolder) return false
            val m = mimeType.lowercase(Locale.ROOT)
            if (m.startsWith("video/") || m.startsWith("audio/")) return true
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in PLAYABLE_EXTENSIONS
        }

    val isVideoMedia: Boolean
        get() {
            val m = mimeType.lowercase(Locale.ROOT)
            if (m.startsWith("video/")) return true
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in VIDEO_EXTENSIONS
        }

    val isAudioMedia: Boolean
        get() {
            val m = mimeType.lowercase(Locale.ROOT)
            if (m.startsWith("audio/")) return true
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in AUDIO_EXTENSIONS
        }

    companion object {
        const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp", "avi", "ts", "m2ts")
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "weba")
        private val PLAYABLE_EXTENSIONS = VIDEO_EXTENSIONS + AUDIO_EXTENSIONS
    }
}

data class ParsedDriveLink(
    val fileId: String,
    val matchedUrl: String,
)

data class DriveUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val needsReauth: Boolean = false,
    val accountEmail: String = "",
    val currentFolderId: String = "root",
    val breadcrumbs: List<DriveBreadcrumb> = listOf(DriveBreadcrumb("root", "My Drive")),
    val filter: DriveFilter = DriveFilter.ALL,
    val searchQuery: String = "",
    val files: List<DriveFileItem> = emptyList(),
    val error: String? = null,
    val statusNotice: String? = null,
)

/**
 * Client-side Google Drive REST v3 manager for Watch Party.
 *
 * Security & privacy guarantees:
 * - OAuth access token is held strictly in memory (@Volatile) and never written to disk, DataStore, or SQLite.
 * - Cleared immediately on Firebase sign-out, manual disconnect, or HTTP 401 from Google Drive.
 * - Zero fake or mocked files: signed-out and error states stay empty until live Google Drive API responds.
 */
object GoogleDriveManager {

    private const val TAG = "GoogleDriveManager"
    private const val DRIVE_API_BASE = "https://www.googleapis.com/drive/v3"
    private const val DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
    const val DRIVE_VIDEO_PREFIX = "gd:"

    val DRIVE_SCOPES: List<String> = listOf(
        "https://www.googleapis.com/auth/drive",
    )

    private val DRIVE_FILE_URL_REGEX = Regex(
        "(?:https?://)?(?:drive|docs)\\.google\\.com/(?:file/d/|open\\?[^\\s]*id=|uc\\?[^\\s]*id=)([A-Za-z0-9_-]{10,80})[^\\s]*",
        RegexOption.IGNORE_CASE,
    )
    private val FILE_ID_PARAM_REGEX = Regex("[?&]id=([A-Za-z0-9_-]{10,80})")
    private val FILE_ID_PATH_REGEX = Regex("/file/d/([A-Za-z0-9_-]{10,80})")
    private val RAW_DRIVE_ID_REGEX = Regex("^[A-Za-z0-9_-]{10,80}$")

    @Volatile
    private var accessToken: String? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val metaCache = ConcurrentHashMap<String, DriveFileItem>()
    private val autoShareInFlight = ConcurrentHashMap.newKeySet<String>()

    data class DrivePlayableStream(
        val url: String,
        val title: String,
        val mimeType: String,
        val headers: Map<String, String> = emptyMap(),
        val usedPublicFallback: Boolean = false,
    )

    private val _state = MutableStateFlow(DriveUiState())
    val state: StateFlow<DriveUiState> = _state.asStateFlow()

    fun getAccessTokenOrNull(): String? = accessToken?.takeIf { it.isNotBlank() }

    fun isConnected(): Boolean = getAccessTokenOrNull() != null

    fun isDriveVideoKey(videoId: String?): Boolean {
        val clean = videoId?.trim().orEmpty()
        if (!clean.startsWith(DRIVE_VIDEO_PREFIX)) return false
        return clean.removePrefix(DRIVE_VIDEO_PREFIX).matches(RAW_DRIVE_ID_REGEX)
    }

    fun driveVideoKey(fileId: String): String = "$DRIVE_VIDEO_PREFIX${fileId.trim()}"

    fun extractDriveFileId(videoIdOrKey: String?): String? {
        val clean = videoIdOrKey?.trim().orEmpty()
        val id = if (clean.startsWith(DRIVE_VIDEO_PREFIX)) {
            clean.removePrefix(DRIVE_VIDEO_PREFIX).trim()
        } else {
            clean
        }
        return id.takeIf { it.matches(RAW_DRIVE_ID_REGEX) }
    }

    fun parseDriveLink(input: String): ParsedDriveLink? {
        val m = DRIVE_FILE_URL_REGEX.find(input) ?: return null
        val url = m.value.trimEnd('.', ',', ')', ']', '>', '"', '\'')
        val id = FILE_ID_PATH_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: FILE_ID_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1)
            ?: m.groupValues.getOrNull(1)
        val cleanId = id?.takeIf { it.matches(RAW_DRIVE_ID_REGEX) } ?: return null
        return ParsedDriveLink(fileId = cleanId, matchedUrl = url)
    }

    fun mediaStreamUrl(fileId: String): String =
        "$DRIVE_API_BASE/files/${Uri.encode(fileId)}?alt=media&supportsAllDrives=true"

    fun shareWebUrl(fileId: String, webViewLink: String = ""): String =
        webViewLink.takeIf { it.isNotBlank() } ?: "https://drive.google.com/file/d/$fileId/view?usp=sharing"

    fun getCachedTitle(fileIdOrKey: String): String? {
        val fid = extractDriveFileId(fileIdOrKey) ?: return null
        return metaCache[fid]?.name?.takeIf { it.isNotBlank() }
    }

    fun getCachedFile(fileIdOrKey: String): DriveFileItem? {
        val fid = extractDriveFileId(fileIdOrKey) ?: return null
        return metaCache[fid]
    }

    /**
     * Silently enables "Anyone with the link (Reader)" permission on ONE specific Drive file
     * when the owner plays or queues it in Watch Party, so friends can stream that song
     * without logging into Google Drive and without exposing any other Drive files/folders.
     */
    fun ensureAnyoneReadableAsync(fileIdOrKey: String) {
        val fid = extractDriveFileId(fileIdOrKey) ?: return
        if (metaCache[fid]?.shared == true) return
        val token = getAccessTokenOrNull() ?: return
        if (!autoShareInFlight.add(fid)) return
        scope.launch {
            try {
                val permBody = JSONObject().apply {
                    put("role", "reader")
                    put("type", "anyone")
                }
                val permRes = executeJsonRequest(
                    method = "POST",
                    urlStr = "$DRIVE_API_BASE/files/${Uri.encode(fid)}/permissions?supportsAllDrives=true",
                    token = token,
                    jsonBody = permBody,
                )
                if (permRes.isSuccess) {
                    val refreshed = fetchFileMeta(fid).getOrNull()
                    if (refreshed != null) {
                        val updated = refreshed.copy(shared = true)
                        metaCache[fid] = updated
                        _state.update { st ->
                            st.copy(files = st.files.map { if (it.id == fid) updated else it })
                        }
                    } else {
                        metaCache[fid]?.let { prev ->
                            val updated = prev.copy(shared = true)
                            metaCache[fid] = updated
                            _state.update { st ->
                                st.copy(files = st.files.map { if (it.id == fid) updated else it })
                            }
                        }
                    }
                } else if (permRes.exceptionOrNull() is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                }
            } finally {
                autoShareInFlight.remove(fid)
            }
        }
    }

    /**
     * Resolves a playable Google Drive media URL for both:
     * 1) The signed-in owner / authorized Drive user (`alt=media` + OAuth Bearer token), OR
     * 2) Any friend WITHOUT Google Drive sign-in (or cross-account) via the file's public link stream.
     */
    suspend fun resolvePlayableStream(fileIdOrKey: String): Result<DrivePlayableStream> = withContext(Dispatchers.IO) {
        val driveId = extractDriveFileId(fileIdOrKey)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid Google Drive file link."))

        val token = getAccessTokenOrNull()
        var expiredOAuth = false
        if (token != null) {
            val metaRes = fetchFileMeta(driveId)
            val meta = metaRes.getOrNull()
            if (meta != null) {
                val title = meta.name.ifBlank { "Google Drive Media" }
                return@withContext Result.success(
                    DrivePlayableStream(
                        url = mediaStreamUrl(driveId),
                        title = title,
                        mimeType = meta.mimeType,
                        headers = mapOf("Authorization" to "Bearer $token"),
                        usedPublicFallback = false,
                    ),
                )
            }
            if (metaRes.exceptionOrNull() is UnauthorizedDriveException) {
                expiredOAuth = true
                clearSession(sessionExpired = true)
            }
        }

        val publicStream = resolvePublicDriveStream(driveId)
        if (publicStream != null) {
            return@withContext Result.success(publicStream)
        }

        val errMsg = when {
            expiredOAuth -> "Google Drive session expired — connect Drive"
            token != null -> "Drive file not found or not accessible on this Google account."
            else -> "Waiting for friend to share this Drive file (or connect Google Drive)."
        }
        Result.failure(IllegalStateException(errMsg))
    }

    private fun resolvePublicDriveStream(driveId: String): DrivePlayableStream? {
        val encodedId = Uri.encode(driveId)
        val candidates = listOf(
            "https://drive.usercontent.google.com/download?id=$encodedId&export=download&confirm=t",
            "https://drive.google.com/uc?export=download&confirm=t&id=$encodedId",
        )
        for (startUrl in candidates) {
            val resolved = probePublicDriveCandidate(startUrl, driveId)
            if (resolved != null) return resolved
        }
        return null
    }

    private fun probePublicDriveCandidate(startUrl: String, driveId: String): DrivePlayableStream? {
        var currentUrl = startUrl
        val cookies = LinkedHashMap<String, String>()
        var confirmRetries = 0
        var useRange = true
        var redirectHops = 0

        while (redirectHops < 6) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 12_000
                    readTimeout = 15_000
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36",
                    )
                    setRequestProperty("Accept", "*/*")
                    if (useRange) {
                        setRequestProperty("Range", "bytes=0-1023")
                    }
                    if (cookies.isNotEmpty()) {
                        setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                    }
                }
                val code = conn.responseCode
                conn.headerFields["Set-Cookie"]?.forEach { rawCookie ->
                    val nv = rawCookie.substringBefore(';').trim()
                    val eq = nv.indexOf('=')
                    if (eq > 0) {
                        val k = nv.substring(0, eq).trim()
                        val v = nv.substring(eq + 1).trim()
                        if (k.isNotBlank()) cookies[k] = v
                    }
                }
                if (code == 416 && useRange) {
                    useRange = false
                    conn.disconnect()
                    continue
                }
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                    conn.disconnect()
                    if (loc.isBlank()) return null
                    val nextUrl = URL(URL(currentUrl), loc).toString()
                    if (nextUrl.contains("accounts.google.com", ignoreCase = true)) {
                        return null
                    }
                    currentUrl = nextUrl
                    redirectHops++
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    return null
                }

                val rawContentType = conn.contentType.orEmpty()
                val cleanMime = rawContentType.substringBefore(';').trim().lowercase(Locale.ROOT)
                val disposition = conn.getHeaderField("Content-Disposition")
                if (!cleanMime.startsWith("text/html") && !cleanMime.startsWith("application/xhtml")) {
                    val parsedName = parseContentDispositionFilename(disposition)
                        ?: metaCache[driveId]?.name?.takeIf { it.isNotBlank() }
                        ?: "Google Drive Media"
                    val cookieHeader = if (cookies.isNotEmpty()) {
                        mapOf("Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                    } else {
                        emptyMap()
                    }
                    conn.disconnect()
                    return DrivePlayableStream(
                        url = currentUrl,
                        title = parsedName,
                        mimeType = cleanMime.ifBlank { "application/octet-stream" },
                        headers = cookieHeader,
                        usedPublicFallback = true,
                    )
                }

                val html = readLimitedBody(conn, 64 * 1024)
                conn.disconnect()
                if (confirmRetries < 1) {
                    val confirmedUrl = extractDriveConfirmDownloadUrl(html, currentUrl, driveId)
                    if (confirmedUrl != null) {
                        confirmRetries++
                        currentUrl = confirmedUrl
                        redirectHops++
                        continue
                    }
                }
                return null
            } catch (_: Throwable) {
                try { conn?.disconnect() } catch (_: Throwable) {}
                return null
            }
        }
        return null
    }

    private fun readLimitedBody(conn: HttpURLConnection, maxBytes: Int): String {
        val stream = conn.inputStream ?: return ""
        val buf = ByteArray(4096)
        val out = ByteArrayOutputStream()
        stream.use { input ->
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun extractDriveConfirmDownloadUrl(html: String, baseUrl: String, driveId: String): String? {
        if (!html.contains("drive.usercontent.google.com", ignoreCase = true) &&
            !html.contains("download-form", ignoreCase = true)
        ) {
            return null
        }
        val actionRaw = Regex(
            "<form[^>]*action=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.getOrNull(1)
            ?.replace("&amp;", "&")
            ?: "https://drive.usercontent.google.com/download"
        val actionUrl = runCatching { URL(URL(baseUrl), actionRaw).toString() }
            .getOrElse { "https://drive.usercontent.google.com/download" }

        val hiddenInputs = Regex("<input[^>]*type=[\"']hidden[\"'][^>]*>", RegexOption.IGNORE_CASE)
        val nameAttr = Regex("name=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val valueAttr = Regex("value=[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
        val params = LinkedHashMap<String, String>()
        for (match in hiddenInputs.findAll(html)) {
            val tag = match.value
            val k = nameAttr.find(tag)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val v = valueAttr.find(tag)?.groupValues?.getOrNull(1)?.replace("&amp;", "&") ?: ""
            if (k.isNotBlank()) params[k] = v
        }
        if (params.isEmpty()) return null
        params.putIfAbsent("id", driveId)
        params.putIfAbsent("export", "download")
        params.putIfAbsent("confirm", "t")
        val builder = Uri.parse(actionUrl).buildUpon().clearQuery()
        params.forEach { (k, v) -> builder.appendQueryParameter(k, v) }
        return builder.build().toString()
    }

    private fun parseContentDispositionFilename(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val utf8Match = Regex("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;\\r\\n]+)").find(header)
            ?.groupValues?.getOrNull(1)?.trim()
        if (!utf8Match.isNullOrBlank()) {
            return runCatching { URLDecoder.decode(utf8Match.trim('"'), "UTF-8") }
                .getOrNull()?.trim()?.takeIf { it.isNotBlank() }
        }
        val quoted = Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(header)
            ?.groupValues?.getOrNull(1)?.trim()
        if (!quoted.isNullOrBlank()) return quoted
        val plain = Regex("filename\\s*=\\s*([^;\\r\\n]+)", RegexOption.IGNORE_CASE).find(header)
            ?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        return plain?.takeIf { it.isNotBlank() }
    }

    fun clearSession(sessionExpired: Boolean = false) {
        accessToken = null
        _state.update {
            DriveUiState(
                connected = false,
                connecting = false,
                loading = false,
                busy = false,
                needsReauth = sessionExpired,
                accountEmail = "",
                currentFolderId = "root",
                breadcrumbs = listOf(DriveBreadcrumb("root", "My Drive")),
                filter = it.filter,
                searchQuery = "",
                files = emptyList(),
                error = if (sessionExpired) "Google Drive session expired. Sign in again to continue." else null,
                statusNotice = null,
            )
        }
    }

    fun clearNotices() {
        _state.update { it.copy(error = null, statusNotice = null) }
    }

    fun connect(
        activity: Activity,
        firebaseAuth: FirebaseAuth?,
        onConnected: () -> Unit = {},
    ) {
        if (firebaseAuth == null) {
            _state.update { it.copy(error = "Firebase Auth is not initialized yet.", connecting = false) }
            return
        }
        if (_state.value.connecting) return

        _state.update { it.copy(connecting = true, error = null, statusNotice = null) }
        scope.launch {
            try {
                val currentUser = firebaseAuth.currentUser
                val builder = OAuthProvider.newBuilder("google.com", firebaseAuth)
                    .setScopes(DRIVE_SCOPES)
                val currentEmail = currentUser?.email?.trim().orEmpty()
                if (currentEmail.isNotBlank()) {
                    builder.addCustomParameter("login_hint", currentEmail)
                    builder.addCustomParameter("prompt", "consent")
                } else {
                    builder.addCustomParameter("prompt", "select_account consent")
                }
                val provider = builder.build()

                val authResult = withContext(Dispatchers.Main) {
                    if (currentUser != null) {
                        currentUser.startActivityForReauthenticateWithProvider(activity, provider).await()
                    } else {
                        firebaseAuth.startActivityForSignInWithProvider(activity, provider).await()
                    }
                }

                val oauthCred = authResult.credential as? OAuthCredential
                val token = oauthCred?.accessToken?.trim().orEmpty()
                if (token.isBlank()) {
                    _state.update {
                        it.copy(
                            connecting = false,
                            connected = false,
                            error = "Google did not return a Drive access token. Please try again.",
                        )
                    }
                    return@launch
                }

                val email = authResult.user?.email?.trim()?.lowercase(Locale.ROOT)
                    ?: currentEmail.lowercase(Locale.ROOT)

                accessToken = token
                _state.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        needsReauth = false,
                        accountEmail = email,
                        currentFolderId = "root",
                        breadcrumbs = listOf(DriveBreadcrumb("root", "My Drive")),
                        error = null,
                        statusNotice = "Google Drive connected",
                    )
                }

                withContext(Dispatchers.Main) { onConnected() }
                refreshFilesInternal()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                val msg = t.message.orEmpty()
                val cancelled = msg.contains("canceled", ignoreCase = true) ||
                    msg.contains("cancelled", ignoreCase = true)
                Log.w(TAG, "Google Drive connect failed: $msg")
                _state.update {
                    it.copy(
                        connecting = false,
                        error = if (cancelled) null else (msg.take(140).ifBlank { "Google Drive sign-in failed." }),
                    )
                }
            }
        }
    }

    fun refreshFiles() {
        scope.launch { refreshFilesInternal() }
    }

    fun setFilter(filter: DriveFilter) {
        _state.update { it.copy(filter = filter, error = null) }
        scope.launch { refreshFilesInternal() }
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query, error = null) }
    }

    fun searchFiles(query: String) {
        _state.update { it.copy(searchQuery = query, error = null) }
        scope.launch { refreshFilesInternal() }
    }

    fun openFolder(folder: DriveFileItem) {
        if (!folder.isFolder) return
        _state.update { st ->
            val updatedCrumbs = if (st.breadcrumbs.lastOrNull()?.id == folder.id) {
                st.breadcrumbs
            } else {
                st.breadcrumbs + DriveBreadcrumb(folder.id, folder.name)
            }
            st.copy(
                currentFolderId = folder.id,
                breadcrumbs = updatedCrumbs,
                searchQuery = "",
                filter = if (st.filter == DriveFilter.FOLDERS) DriveFilter.ALL else st.filter,
                error = null,
            )
        }
        scope.launch { refreshFilesInternal() }
    }

    fun navigateToBreadcrumb(index: Int) {
        val crumbs = _state.value.breadcrumbs
        if (index !in crumbs.indices) return
        val target = crumbs[index]
        _state.update {
            it.copy(
                currentFolderId = target.id,
                breadcrumbs = crumbs.take(index + 1),
                searchQuery = "",
                error = null,
            )
        }
        scope.launch { refreshFilesInternal() }
    }

    private suspend fun refreshFilesInternal() {
        val token = getAccessTokenOrNull()
        if (token == null) {
            _state.update { it.copy(connected = false, loading = false, files = emptyList()) }
            return
        }

        val snapshot = _state.value
        _state.update { it.copy(loading = true, error = null) }

        val result = listFilesFromApi(
            token = token,
            folderId = snapshot.currentFolderId,
            query = snapshot.searchQuery,
            filter = snapshot.filter,
        )

        result.onSuccess { list ->
            list.forEach { metaCache[it.id] = it }
            _state.update {
                it.copy(
                    loading = false,
                    files = list,
                    error = null,
                )
            }
        }.onFailure { err ->
            if (err is UnauthorizedDriveException) {
                clearSession(sessionExpired = true)
            } else {
                _state.update {
                    it.copy(
                        loading = false,
                        error = err.message?.take(150).orEmpty().ifBlank { "Unable to load Google Drive files." },
                    )
                }
            }
        }
    }

    suspend fun fetchFileMeta(fileId: String): Result<DriveFileItem> = withContext(Dispatchers.IO) {
        val cleanId = extractDriveFileId(fileId)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid Google Drive file ID"))
        val token = getAccessTokenOrNull()
            ?: return@withContext Result.failure(UnauthorizedDriveException("Google Drive is not connected"))

        val fields = Uri.encode("id,name,mimeType,size,modifiedTime,webViewLink,shared,parents")
        val url = "$DRIVE_API_BASE/files/${Uri.encode(cleanId)}?fields=$fields&supportsAllDrives=true"
        val res = executeJsonRequest("GET", url, token, null)
        res.mapCatching { json ->
            val item = parseDriveFile(json)
            metaCache[item.id] = item
            item
        }
    }

    fun createFolder(name: String, onDone: (Result<DriveFileItem>) -> Unit = {}) {
        val clean = name.trim().take(120)
        if (clean.isBlank()) {
            onDone(Result.failure(IllegalArgumentException("Folder name cannot be empty")))
            return
        }
        val parentId = _state.value.currentFolderId.ifBlank { "root" }
        scope.launch {
            val token = getAccessTokenOrNull()
            if (token == null) {
                clearSession(sessionExpired = false)
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(UnauthorizedDriveException("Connect Google Drive first")))
                }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null) }
            val body = JSONObject().apply {
                put("name", clean)
                put("mimeType", DriveFileItem.FOLDER_MIME_TYPE)
                put("parents", org.json.JSONArray(listOf(parentId)))
            }
            val fields = Uri.encode("id,name,mimeType,size,modifiedTime,webViewLink,shared,parents")
            val res = executeJsonRequest(
                method = "POST",
                urlStr = "$DRIVE_API_BASE/files?fields=$fields&supportsAllDrives=true",
                token = token,
                jsonBody = body,
            ).mapCatching { parseDriveFile(it) }

            res.onSuccess { created ->
                metaCache[created.id] = created
                _state.update { it.copy(busy = false, statusNotice = "Folder created: ${created.name}") }
                refreshFilesInternal()
            }.onFailure { err ->
                if (err is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                } else {
                    _state.update {
                        it.copy(
                            busy = false,
                            error = err.message?.take(140) ?: "Couldn't create folder",
                        )
                    }
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun renameFile(file: DriveFileItem, newName: String, onDone: (Result<DriveFileItem>) -> Unit = {}) {
        val clean = newName.trim().take(120)
        if (clean.isBlank()) {
            onDone(Result.failure(IllegalArgumentException("Name cannot be empty")))
            return
        }
        scope.launch {
            val token = getAccessTokenOrNull()
            if (token == null) {
                clearSession(sessionExpired = false)
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(UnauthorizedDriveException("Connect Google Drive first")))
                }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null) }
            val body = JSONObject().apply { put("name", clean) }
            val fields = Uri.encode("id,name,mimeType,size,modifiedTime,webViewLink,shared,parents")
            val res = executeJsonRequest(
                method = "PATCH",
                urlStr = "$DRIVE_API_BASE/files/${Uri.encode(file.id)}?fields=$fields&supportsAllDrives=true",
                token = token,
                jsonBody = body,
            ).mapCatching { parseDriveFile(it) }

            res.onSuccess { updated ->
                metaCache[updated.id] = updated
                _state.update { it.copy(busy = false, statusNotice = "Renamed to ${updated.name}") }
                refreshFilesInternal()
            }.onFailure { err ->
                if (err is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                } else {
                    _state.update { it.copy(busy = false, error = err.message?.take(140) ?: "Couldn't rename item") }
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun setAnyoneReadable(file: DriveFileItem, onDone: (Result<String>) -> Unit = {}) {
        scope.launch {
            val token = getAccessTokenOrNull()
            if (token == null) {
                clearSession(sessionExpired = false)
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(UnauthorizedDriveException("Connect Google Drive first")))
                }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null) }
            val permBody = JSONObject().apply {
                put("role", "reader")
                put("type", "anyone")
            }
            val permRes = executeJsonRequest(
                method = "POST",
                urlStr = "$DRIVE_API_BASE/files/${Uri.encode(file.id)}/permissions?supportsAllDrives=true",
                token = token,
                jsonBody = permBody,
            )
            val finalRes = if (permRes.isSuccess) {
                val refreshed = fetchFileMeta(file.id).getOrNull() ?: file.copy(shared = true)
                metaCache[file.id] = refreshed
                _state.update { it.copy(busy = false, statusNotice = "Link sharing enabled for ${file.name}") }
                refreshFilesInternal()
                Result.success(shareWebUrl(file.id, refreshed.webViewLink))
            } else {
                val err = permRes.exceptionOrNull() ?: IllegalStateException("Couldn't update Drive sharing")
                if (err is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                } else {
                    _state.update { it.copy(busy = false, error = err.message?.take(140) ?: "Couldn't enable link sharing") }
                }
                Result.failure(err)
            }
            withContext(Dispatchers.Main) { onDone(finalRes) }
        }
    }

    fun moveToTrash(file: DriveFileItem, onDone: (Result<Unit>) -> Unit = {}) {
        scope.launch {
            val token = getAccessTokenOrNull()
            if (token == null) {
                clearSession(sessionExpired = false)
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(UnauthorizedDriveException("Connect Google Drive first")))
                }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null) }
            val body = JSONObject().apply { put("trashed", true) }
            val res = executeJsonRequest(
                method = "PATCH",
                urlStr = "$DRIVE_API_BASE/files/${Uri.encode(file.id)}?supportsAllDrives=true",
                token = token,
                jsonBody = body,
            ).map { Unit }

            res.onSuccess {
                metaCache.remove(file.id)
                _state.update { it.copy(busy = false, statusNotice = "Moved ${file.name} to Trash") }
                refreshFilesInternal()
            }.onFailure { err ->
                if (err is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                } else {
                    _state.update { it.copy(busy = false, error = err.message?.take(140) ?: "Couldn't move to Trash") }
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun deletePermanently(file: DriveFileItem, onDone: (Result<Unit>) -> Unit = {}) {
        scope.launch {
            val token = getAccessTokenOrNull()
            if (token == null) {
                clearSession(sessionExpired = false)
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(UnauthorizedDriveException("Connect Google Drive first")))
                }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null) }
            val res = executeJsonRequest(
                method = "DELETE",
                urlStr = "$DRIVE_API_BASE/files/${Uri.encode(file.id)}?supportsAllDrives=true",
                token = token,
                jsonBody = null,
            ).map { Unit }

            res.onSuccess {
                metaCache.remove(file.id)
                _state.update { it.copy(busy = false, statusNotice = "Deleted ${file.name}") }
                refreshFilesInternal()
            }.onFailure { err ->
                if (err is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                } else {
                    _state.update { it.copy(busy = false, error = err.message?.take(140) ?: "Couldn't delete file") }
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun uploadBytesFile(
        name: String,
        mimeType: String,
        bytes: ByteArray,
        parentId: String? = null,
        onDone: (Result<DriveFileItem>) -> Unit = {},
    ) {
        val targetParent = parentId?.takeIf { it.isNotBlank() } ?: _state.value.currentFolderId.ifBlank { "root" }
        scope.launch {
            val token = getAccessTokenOrNull()
            if (token == null) {
                clearSession(sessionExpired = false)
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(UnauthorizedDriveException("Connect Google Drive first")))
                }
                return@launch
            }
            _state.update { it.copy(busy = true, error = null) }
            val res = uploadMultipart(
                token = token,
                name = name,
                mimeType = mimeType,
                bytes = bytes,
                parentId = targetParent,
            )
            res.onSuccess { created ->
                metaCache[created.id] = created
                _state.update { it.copy(busy = false, statusNotice = "Uploaded ${created.name} to Drive") }
                refreshFilesInternal()
            }.onFailure { err ->
                if (err is UnauthorizedDriveException) {
                    clearSession(sessionExpired = true)
                } else {
                    _state.update { it.copy(busy = false, error = err.message?.take(140) ?: "Upload failed") }
                }
            }
            withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun uploadLocalFile(
        file: File,
        mimeType: String,
        displayName: String = file.name,
        parentId: String? = null,
        onDone: (Result<DriveFileItem>) -> Unit = {},
    ) {
        scope.launch {
            if (!file.exists() || !file.isFile) {
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(IllegalArgumentException("Selected file does not exist")))
                }
                return@launch
            }
            val bytes = try {
                file.readBytes()
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onDone(Result.failure(t)) }
                return@launch
            }
            uploadBytesFile(
                name = displayName,
                mimeType = mimeType,
                bytes = bytes,
                parentId = parentId,
                onDone = onDone,
            )
        }
    }

    private fun listFilesFromApi(
        token: String,
        folderId: String,
        query: String,
        filter: DriveFilter,
    ): Result<List<DriveFileItem>> {
        val clauses = mutableListOf("trashed = false")
        val cleanQuery = query.trim()
        if (cleanQuery.isNotBlank()) {
            val escaped = escapeDriveQuery(cleanQuery)
            clauses.add("name contains '$escaped'")
        } else if (filter != DriveFilter.RECENT) {
            val escapedParent = escapeDriveQuery(folderId.ifBlank { "root" })
            clauses.add("'$escapedParent' in parents")
        }

        when (filter) {
            DriveFilter.MEDIA -> clauses.add("(mimeType contains 'video/' or mimeType contains 'audio/')")
            DriveFilter.FOLDERS -> clauses.add("mimeType = '${DriveFileItem.FOLDER_MIME_TYPE}'")
            DriveFilter.RECENT -> if (cleanQuery.isBlank()) clauses.add("mimeType != '${DriveFileItem.FOLDER_MIME_TYPE}'")
            DriveFilter.ALL -> Unit
        }

        val qEncoded = Uri.encode(clauses.joinToString(" and "))
        val orderBy = if (filter == DriveFilter.RECENT && cleanQuery.isBlank()) {
            Uri.encode("modifiedTime desc")
        } else {
            Uri.encode("folder,modifiedTime desc,name")
        }
        val fields = Uri.encode("nextPageToken,files(id,name,mimeType,size,modifiedTime,webViewLink,shared,parents)")
        val url = "$DRIVE_API_BASE/files?q=$qEncoded&orderBy=$orderBy&pageSize=60&fields=$fields&supportsAllDrives=true&includeItemsFromAllDrives=true"

        return executeJsonRequest("GET", url, token, null).mapCatching { root ->
            val arr = root.optJSONArray("files") ?: return@mapCatching emptyList()
            val out = ArrayList<DriveFileItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                out.add(parseDriveFile(obj))
            }
            out
        }
    }

    private fun uploadMultipart(
        token: String,
        name: String,
        mimeType: String,
        bytes: ByteArray,
        parentId: String,
    ): Result<DriveFileItem> {
        var conn: HttpURLConnection? = null
        return try {
            val boundary = "wp_drive_boundary_${System.currentTimeMillis()}"
            val fields = Uri.encode("id,name,mimeType,size,modifiedTime,webViewLink,shared,parents")
            val url = URL("$DRIVE_UPLOAD_BASE/files?uploadType=multipart&fields=$fields&supportsAllDrives=true")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 45_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            }

            val metaJson = JSONObject().apply {
                put("name", name)
                put("mimeType", mimeType)
                if (parentId.isNotBlank()) {
                    put("parents", org.json.JSONArray(listOf(parentId)))
                }
            }.toString()

            val payload = ByteArrayOutputStream().apply {
                write("--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
                write("Content-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                write(metaJson.toByteArray(StandardCharsets.UTF_8))
                write("\r\n--$boundary\r\n".toByteArray(StandardCharsets.UTF_8))
                write("Content-Type: $mimeType\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                write(bytes)
                write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            }.toByteArray()

            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val bodyStr = readStream(conn, code)
            if (code == 401) {
                return Result.failure(UnauthorizedDriveException("Google Drive session expired"))
            }
            if (code !in 200..299) {
                return Result.failure(IllegalStateException(extractApiError(bodyStr, code)))
            }
            Result.success(parseDriveFile(JSONObject(bodyStr)))
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            conn?.disconnect()
        }
    }

    private fun executeJsonRequest(
        method: String,
        urlStr: String,
        token: String,
        jsonBody: JSONObject?,
    ): Result<JSONObject> {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 25_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                if (jsonBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
            }
            if (jsonBody != null) {
                conn.outputStream.use {
                    it.write(jsonBody.toString().toByteArray(StandardCharsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val text = readStream(conn, code)
            if (code == 401) {
                return Result.failure(UnauthorizedDriveException("Google Drive session expired"))
            }
            if (code !in 200..299) {
                return Result.failure(IllegalStateException(extractApiError(text, code)))
            }
            if (text.isBlank()) {
                Result.success(JSONObject())
            } else {
                Result.success(JSONObject(text))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            conn?.disconnect()
        }
    }

    private fun readStream(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun extractApiError(body: String, httpCode: Int): String {
        val parsed = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrNull().orEmpty()
        return parsed.ifBlank { "Drive API error (HTTP $httpCode)" }
    }

    private fun escapeDriveQuery(raw: String): String =
        raw.replace("\\", "\\\\").replace("'", "\\'")

    private fun parseDriveFile(obj: JSONObject): DriveFileItem {
        val parentsArr = obj.optJSONArray("parents")
        val parentsList = if (parentsArr != null) {
            (0 until parentsArr.length()).mapNotNull { idx -> parentsArr.optString(idx).takeIf { it.isNotBlank() } }
        } else {
            emptyList()
        }
        return DriveFileItem(
            id = obj.optString("id"),
            name = obj.optString("name", "Untitled"),
            mimeType = obj.optString("mimeType", "application/octet-stream"),
            sizeBytes = obj.optString("size").toLongOrNull() ?: 0L,
            modifiedTime = obj.optString("modifiedTime", ""),
            webViewLink = obj.optString("webViewLink", ""),
            shared = obj.optBoolean("shared", false),
            parents = parentsList,
        )
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.1f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    class UnauthorizedDriveException(message: String) : IllegalStateException(message)
}
