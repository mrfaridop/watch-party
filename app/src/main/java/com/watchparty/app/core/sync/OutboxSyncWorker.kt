package com.watchparty.app.core.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.firestore.FieldValue
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.MessageStatus
import com.watchparty.app.core.db.WatchPartyDb
import com.watchparty.app.core.push.WatchPartyFirebase
import com.watchparty.app.core.voice.VoiceNoteCloudSync
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

/**
 * WorkManager offline retry queue for outgoing chat messages and voice-note uploads.
 * Automatically drains `pending_outbox` in SQLite once network connectivity returns.
 */
class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "OutboxSyncWorker"
        private const val UNIQUE_WORK = "watchparty_outbox_sync"
        private const val MAX_ATTEMPTS = 5
        const val KIND_CHAT_TEXT = "CHAT_TEXT"
        const val KIND_VOICE_NOTE = "VOICE_NOTE"

        fun enqueue(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.KEEP, req)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "WorkManager enqueue skipped: ${t.message}")
            }
        }
    }

    override suspend fun doWork(): Result {
        val appCtx = applicationContext
        AppSettingsStore.init(appCtx)
        AppSettingsStore.awaitLoaded()
        val db = WatchPartyDb.get(appCtx)
        val pending = db.loadPendingOutbox(limit = 30)
        if (pending.isEmpty()) return Result.success()

        val fbUser = WatchPartyFirebase.auth(appCtx)?.currentUser
        val uid = fbUser?.uid
        val firestore = WatchPartyFirebase.firestore(appCtx)
        if (uid.isNullOrBlank() || firestore == null) {
            return Result.retry()
        }

        val senderName = AppSettingsStore.savedNameFlow.value.trim()
            .ifBlank { fbUser.displayName?.trim().orEmpty() }
            .ifBlank { fbUser.email?.substringBefore("@").orEmpty() }
            .ifBlank { "Member" }
            .take(48)
        var needsRetry = false

        for (item in pending) {
            if (item.attempts >= MAX_ATTEMPTS) {
                db.updateMessageStatus(item.roomCode, item.msgId, MessageStatus.FAILED)
                db.deleteOutboxItem(item.id)
                continue
            }
            val msgRef = firestore.collection("rooms")
                .document(item.roomCode)
                .collection("messages")
                .document(item.msgId)
            try {
                val finalWireText = if (item.kind == KIND_VOICE_NOTE) {
                    val remoteUrl = if (!item.localFilePath.isNullOrBlank()) {
                        VoiceNoteCloudSync.uploadVoiceNote(appCtx, item.roomCode, item.msgId, item.localFilePath)
                    } else {
                        null
                    }
                    if (!item.localFilePath.isNullOrBlank() && remoteUrl == null) {
                        db.incrementOutboxAttempt(item.id, "Voice note upload failed")
                        needsRetry = true
                        continue
                    }
                    if (remoteUrl != null) {
                        db.setMessageRemoteVoiceUrl(item.roomCode, item.msgId, remoteUrl)
                    }
                    ChatProtocol.encodeVoiceNote(
                        durationSec = item.durationSec.coerceAtLeast(1),
                        label = "Voice note",
                        remoteUrl = remoteUrl,
                    )
                } else {
                    item.payload.trim().take(ChatProtocol.MAX_WIRE_LEN)
                }

                if (finalWireText.isBlank()) {
                    db.deleteOutboxItem(item.id)
                    continue
                }

                val payload = hashMapOf<String, Any>(
                    "id" to item.msgId,
                    "senderUid" to uid,
                    "senderClientId" to "outbox-$uid".take(64),
                    "name" to senderName,
                    "text" to finalWireText,
                    "ts" to item.createdAtMs,
                    "createdAt" to FieldValue.serverTimestamp(),
                )
                msgRef.set(payload).await()

                db.updateMessageStatus(item.roomCode, item.msgId, MessageStatus.SENT)
                db.deleteOutboxItem(item.id)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val alreadyDelivered = try {
                    msgRef.get().await().exists()
                } catch (_: Throwable) {
                    false
                }
                if (alreadyDelivered) {
                    db.updateMessageStatus(item.roomCode, item.msgId, MessageStatus.SENT)
                    db.deleteOutboxItem(item.id)
                } else {
                    Log.w(TAG, "Outbox item ${item.msgId} retry scheduled: ${t.message}")
                    db.incrementOutboxAttempt(item.id, t.message.orEmpty().take(160))
                    needsRetry = true
                }
            }
        }
        return if (needsRetry) Result.retry() else Result.success()
    }
}
