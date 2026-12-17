package com.watchparty.app.core.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.IncomingRoomInvite
import com.watchparty.app.MainActivity
import com.watchparty.app.R
import com.watchparty.app.RoomInviteNotifier

/**
 * Handles high-priority FCM data payloads so incoming Watch Party call invites
 * and chat alerts wake the device even when the app process has been killed.
 */
class WpFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val CHAT_CHANNEL_ID = "watchparty_chat_alerts"
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        FcmTokenManager.onNewToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        AppSettingsStore.init(applicationContext)
        com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(applicationContext)
        com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(applicationContext)
        com.watchparty.app.core.keepalive.PresenceService.start(applicationContext)
        com.watchparty.app.core.sync.DeviceHeartbeatWorker.runExpeditedNow(applicationContext)
        val data = message.data
        val type = data["type"].orEmpty().trim().lowercase()

        when (type) {
            "room_invite", "group_invite" -> {
                val roomCode = data["roomCode"].orEmpty().trim().uppercase()
                if (roomCode.length != 12) return
                val fromName = data["fromName"].orEmpty().trim()
                    .ifBlank { data["groupTitle"].orEmpty().trim() }
                    .ifBlank { "Friend" }
                val fromEmail = data["fromEmail"].orEmpty().trim().lowercase()
                val inviteId = data["inviteId"].orEmpty().trim()
                val inviteAtMs = data["inviteAtMs"]?.toLongOrNull() ?: System.currentTimeMillis()
                RoomInviteNotifier.showIncomingInviteNotification(
                    context = applicationContext,
                    invite = IncomingRoomInvite(
                        inviteId = inviteId,
                        roomCode = roomCode,
                        fromEmail = fromEmail,
                        fromName = fromName,
                        inviteAtMs = inviteAtMs,
                        isGroup = (type == "group_invite"),
                    ),
                )
            }
            "chat_message" -> {
                val title = data["title"].orEmpty().ifBlank { message.notification?.title.orEmpty() }.ifBlank { "Watch Party" }
                val body = data["body"].orEmpty().ifBlank { message.notification?.body.orEmpty() }
                if (body.isNotBlank()) showChatNotification(title, body, data["roomCode"].orEmpty())
            }
            else -> {
                val notif = message.notification ?: return
                val body = notif.body.orEmpty()
                if (body.isNotBlank()) showChatNotification(notif.title ?: "Watch Party", body, data["roomCode"].orEmpty())
            }
        }
    }

    private fun showChatNotification(title: String, body: String, roomCode: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(CHAT_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHAT_CHANNEL_ID, "Chat Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "New Watch Party chat messages"
                    },
                )
            }
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (roomCode.length == 12) {
                putExtra(RoomInviteNotifier.EXTRA_ROOM_CODE, roomCode.uppercase())
            }
        }
        val pi = PendingIntent.getActivity(
            this,
            51_000 + (roomCode.hashCode() and 0x7FF),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, CHAT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watchparty)
            .setColor(0xFF00A884.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(this).notify(51_000 + (System.currentTimeMillis() % 900).toInt(), notif)
        } catch (_: Throwable) {
        }
    }
}
