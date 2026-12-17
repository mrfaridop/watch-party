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
        "https://www.googleapis.com/auth/drive.activity",
        "https://www.googleapis.com/auth/drive.activity.readonly",
        "https://www.googleapis.com/auth/drive.appdata",
        "https://www.googleapis.com/auth/drive.apps.readonly",
        "https://www.googleapis.com/auth/drive.file",
        "https://www.googleapis.com/auth/drive.install",
        "https://www.googleapis.com/auth/drive.meet.readonly",
        "https://www.googleapis.com/auth/drive.metadata",
        "https://www.googleapis.com/auth/drive.metadata.readonly",
        "https://www.googleapis.com/auth/drive.photos.readonly",
        "https://www.googleapis.com/auth/drive.readonly",
        "https://www.googleapis.com/auth/drive.scripts",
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
