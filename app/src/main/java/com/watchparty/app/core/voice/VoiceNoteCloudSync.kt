package com.watchparty.app.core.voice

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import com.watchparty.app.core.push.WatchPartyFirebase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cloud sync layer for AAC/M4A voice notes via Firebase Storage with local caching.
 * Gracefully degrades to local-only playback if Storage rules aren't deployed or offline.
 */
object VoiceNoteCloudSync {
    private const val TAG = "VoiceNoteCloudSync"
    private const val MAX_VOICE_BYTES = 8L * 1024L * 1024L

    suspend fun uploadVoiceNote(
        context: Context,
        roomCode: String,
        msgId: String,
        localFilePath: String,
    ): String? = withContext(Dispatchers.IO) {
        val f = File(localFilePath)
        if (!f.exists() || !f.canRead() || f.length() !in 512L..MAX_VOICE_BYTES) {
            return@withContext null
        }
        val safeRoom = roomCode.trim().uppercase().filter { it.isLetterOrDigit() }.take(16)
        val safeId = msgId.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80)
        if (safeRoom.isBlank() || safeId.isBlank()) return@withContext null
        val fbApp = WatchPartyFirebase.app(context) ?: return@withContext null

        var activeUploadTask: com.google.firebase.storage.UploadTask? = null
        try {
            val uploaded = withTimeoutOrNull(25_000L) {
                val ref = FirebaseStorage.getInstance(fbApp)
                    .reference
                    .child("voice_notes/$safeRoom/$safeId.m4a")
                val meta = StorageMetadata.Builder()
                    .setContentType("audio/mp4")
                    .setCustomMetadata("roomCode", safeRoom)
                    .build()
                val task = ref.putFile(Uri.fromFile(f), meta)
                activeUploadTask = task
                task.await()
                val url = ref.downloadUrl.await().toString()
                if (url.startsWith("https://")) url else null
            }
            if (uploaded == null) {
                try { activeUploadTask?.cancel() } catch (_: Throwable) {}
            }
            uploaded
        } catch (t: Throwable) {
            try { activeUploadTask?.cancel() } catch (_: Throwable) {}
            Log.w(TAG, "Voice note upload skipped: ${t.message}")
            null
        }
    }

    suspend fun downloadVoiceNoteIfNeeded(
        context: Context,
        msgId: String,
        remoteUrl: String,
    ): String? = withContext(Dispatchers.IO) {
        val cleanUrl = remoteUrl.trim()
        if (!cleanUrl.startsWith("https://")) return@withContext null
        val safeId = msgId.trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80)
        if (safeId.isBlank()) return@withContext null

        val dir = File(context.applicationContext.filesDir, "voice_notes").apply { mkdirs() }
        val target = File(dir, "remote_$safeId.m4a")
        if (target.exists() && target.length() > 512L) {
            return@withContext target.absolutePath
        }
        val tmp = File(dir, "remote_${safeId}_${java.util.UUID.randomUUID().toString().take(8)}.tmp")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) {
                return@withContext null
            }
            var total = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_VOICE_BYTES) {
                            throw IllegalStateException("Voice note too large")
                        }
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }
            if (total > 512L && tmp.renameTo(target)) {
                target.absolutePath
            } else {
                tmp.delete()
                null
            }
        } catch (t: Throwable) {
            tmp.delete()
            Log.w(TAG, "Voice note download failed: ${t.message}")
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }
}
