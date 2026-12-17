package com.watchparty.app.core.keepalive

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.DeviceInstallTracker
import com.watchparty.app.IncomingRoomInvite
import com.watchparty.app.RoomInviteNotifier
import com.watchparty.app.ServerClock
import com.watchparty.app.core.push.FcmTokenManager
import com.watchparty.app.core.push.WatchPartyFirebase
import com.watchparty.app.core.sync.GroupRoomManager
import com.watchparty.app.core.sync.OutboxSyncWorker
import com.watchparty.app.core.voice.AdminLiveTalkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Process-agnostic background recovery helper for Watch Party:
 * - Reconnects Firestore networking if HyperOS / Android 16 froze the socket.
 * - Immediately writes `/deviceInstalls/{installId}` (`lastSeenMs`) so Admin Dashboard
 *   recovers to Online without waiting for a foreground Service or 15m periodic window.
 * - Queries `/pairInvites` and `/groupInvites` with `Source.SERVER` so ringing friend
 *   or group invites ring even if `startForegroundService()` was deferred by Android 16.
 */
object BackgroundPresenceSync {
    private const val TAG = "WatchPartyBgSync"
    private const val WAKELOCK_MS = 10_000L
    private const val NETWORK_WAKE_TIMEOUT_MS = 2_500L
    private const val SERVER_FETCH_TIMEOUT_MS = 5_000L
    private const val INVITE_TTL_MS = 150_000L
    private const val INVITE_FUTURE_SKEW_MS = 45_000L

    private val syncMutex = Mutex()

    suspend fun syncAndCheckInvites(
        context: Context,
        forceCheckin: Boolean = true,
        checkInvites: Boolean = true,
    ): Boolean {
        if (!syncMutex.tryLock()) {
            return true
        }
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = try {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchParty:BgSyncTick")?.apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_MS)
            }
        } catch (_: Throwable) {
            null
        }
        return try {
            AppSettingsStore.init(appCtx)
            AppSettingsStore.awaitLoaded()
            RoomInviteNotifier.ensureChannel(appCtx)

            val auth = WatchPartyFirebase.auth(appCtx)
            val firestore = WatchPartyFirebase.firestore(appCtx)
            val user = auth?.currentUser
            if (user == null || firestore == null) {
                return false
            }

            withTimeoutOrNull(NETWORK_WAKE_TIMEOUT_MS) {
                try {
                    firestore.enableNetwork().await()
                } catch (_: Throwable) {
                }
            }

            val checkedIn = DeviceInstallTracker.checkInNow(
                appContext = appCtx,
                firestore = firestore,
                auth = auth,
                force = forceCheckin,
            )

            val email = user.email?.trim()?.lowercase().orEmpty()
            if (checkInvites && email.isNotBlank()) {
                pollServerInvites(appCtx, firestore, email)
                GroupRoomManager.startListening(appCtx, email)
            }
            if (user.uid.isNotBlank()) {
                AdminLiveTalkManager.startListening(appCtx, firestore, user.uid)
                AdminLiveTalkManager.pollServerCall(appCtx, firestore, user.uid)
            }

            OutboxSyncWorker.enqueue(appCtx)
            FcmTokenManager.refreshAndSync(appCtx)
            checkedIn
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "syncAndCheckInvites error: ${t.message}")
            false
        } finally {
            try {
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Throwable) {
            }
            if (syncMutex.isLocked) {
                syncMutex.unlock()
            }
        }
    }

    suspend fun pollServerInvites(
        context: Context,
        firestore: FirebaseFirestore,
        myEmail: String,
    ) {
        val cleanEmail = myEmail.trim().lowercase()
        if (cleanEmail.isBlank()) return
        val appCtx = context.applicationContext

        val pairDocs = withTimeoutOrNull(SERVER_FETCH_TIMEOUT_MS) {
            try {
                firestore.collection("pairInvites")
                    .whereArrayContains("memberEmails", cleanEmail)
                    .limit(20)
                    .get(Source.SERVER)
                    .await()
                    .documents
            } catch (_: Throwable) {
                null
            }
        }.orEmpty()
        for (doc in pairDocs) {
            handleInviteSnapshotDoc(appCtx, doc, cleanEmail, isGroup = false)
        }

        val groupDocs = withTimeoutOrNull(SERVER_FETCH_TIMEOUT_MS) {
            try {
                firestore.collection("groupInvites")
                    .whereArrayContains("memberEmails", cleanEmail)
                    .limit(25)
                    .get(Source.SERVER)
                    .await()
                    .documents
            } catch (_: Throwable) {
                null
            }
        }.orEmpty()
        for (doc in groupDocs) {
            handleInviteSnapshotDoc(appCtx, doc, cleanEmail, isGroup = true)
        }
    }

    private fun handleInviteSnapshotDoc(
        appCtx: Context,
        doc: DocumentSnapshot,
        cleanEmail: String,
        isGroup: Boolean,
    ) {
        val roomCode = doc.getString("roomCode")?.trim()?.uppercase().orEmpty()
        if (roomCode.length != 12) return

        val inviteStatus = doc.getString("inviteStatus")?.trim().orEmpty()
        val inviteId = doc.getString("inviteId")?.trim().orEmpty()
        val inviteByEmail = doc.getString("inviteByEmail")?.trim()?.lowercase().orEmpty()
        val fallbackLabel = if (isGroup) {
            doc.getString("title")?.trim().orEmpty().ifBlank { "Group Party" }
        } else {
            "Friend"
        }
        val rawSender = doc.getString("inviteByName")?.trim().orEmpty().ifBlank { fallbackLabel }
        val displaySender = if (isGroup) {
            val groupTitle = doc.getString("title")?.trim().orEmpty()
            if (groupTitle.isNotBlank() && !rawSender.contains(groupTitle, ignoreCase = true)) {
                "$rawSender ($groupTitle)".take(48)
            } else {
                rawSender.take(48)
            }
        } else {
            rawSender.take(48)
        }
        val inviteAtMs = doc.getLong("inviteAtMs") ?: 0L
        val docUpdatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L

        val nowMs = ServerClock.nowMs()
        val ageMs = nowMs - inviteAtMs
        val notStaleByDoc = !ServerClock.calibrated || docUpdatedAtMs <= 0L ||
            (nowMs - docUpdatedAtMs) <= 210_000L
        val fresh = inviteStatus == "ringing" &&
            inviteId.isNotBlank() &&
            inviteByEmail.isNotBlank() &&
            inviteByEmail != cleanEmail &&
            inviteAtMs > 0L &&
            ageMs in -INVITE_FUTURE_SKEW_MS..INVITE_TTL_MS &&
            notStaleByDoc &&
            PresenceService.activeRoomCode != roomCode

        if (fresh && RoomInviteNotifier.claimInviteNotification(roomCode, inviteId)) {
            RoomInviteNotifier.showIncomingInviteNotification(
                context = appCtx,
                invite = IncomingRoomInvite(
                    inviteId = inviteId,
                    roomCode = roomCode,
                    fromEmail = inviteByEmail,
                    fromName = displaySender,
                    inviteAtMs = inviteAtMs,
                    isGroup = isGroup,
                ),
            )
        } else if (inviteStatus != "ringing" &&
            RoomInviteNotifier.releaseInviteNotification(roomCode, inviteId)
        ) {
            RoomInviteNotifier.cancelNotification(appCtx, roomCode)
        }
    }
}
