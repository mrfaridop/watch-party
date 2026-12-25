package com.watchparty.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.watchparty.app.core.db.CallDirection
import com.watchparty.app.core.db.WatchPartyDb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class IncomingRoomInvite(
    val inviteId: String,
    val roomCode: String,
    val fromEmail: String,
    val fromName: String,
    val inviteAtMs: Long,
    val isGroup: Boolean = false,
)

object RoomInviteNotifier {
    private const val TAG = "WatchPartyInviteNotif"
    const val CHANNEL_ID = "watchparty_room_invites_v2"
    const val ACTION_JOIN_INVITE = "com.watchparty.app.ACTION_JOIN_INVITE"
    const val ACTION_CANCEL_INVITE = "com.watchparty.app.ACTION_CANCEL_INVITE"
    const val EXTRA_ROOM_CODE = "invite_room_code"
    const val EXTRA_FROM_EMAIL = "invite_from_email"
    const val EXTRA_FROM_NAME = "invite_from_name"
    const val EXTRA_INVITE_ID = "invite_id"
    const val EXTRA_NOTIF_ID = "invite_notif_id"
    const val EXTRA_IS_GROUP = "invite_is_group"

    private val notifiedByRoom = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Returns true only once per (roomCode, inviteId) so foreground + background listeners never double-ring. */
    fun claimInviteNotification(roomCode: String, inviteId: String): Boolean {
        val code = roomCode.trim().uppercase()
        val id = inviteId.trim()
        if (code.isBlank() || id.isBlank()) return false
        if (notifiedByRoom.size > 120) {
            notifiedByRoom.clear()
        }
        val prev = notifiedByRoom.put(code, id)
        return prev != id
    }

    /** Clears claim when an invite ends (cancelled/declined/accepted) so stale notifications get dismissed cleanly. */
    fun releaseInviteNotification(roomCode: String, inviteId: String): Boolean {
        val code = roomCode.trim().uppercase()
        val id = inviteId.trim()
        if (code.isBlank()) return false
        return if (id.isNotBlank()) {
            notifiedByRoom.remove(code, id)
        } else {
            notifiedByRoom.remove(code) != null
        }
    }

    /** Optional in-process listener so tapping Cancel on the notification also updates live UI immediately. */
    @Volatile
    var onRemoteInviteCancelled: ((roomCode: String, inviteId: String) -> Unit)? = null

    fun notificationIdForRoom(roomCode: String): Int =
        40_000 + (roomCode.hashCode() and 0x7FFF)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Room Invites",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Watch Party friend join notifications"
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 240L, 140L, 240L)
            enableLights(true)
            lightColor = 0xFF00A884.toInt()
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(soundUri, audioAttrs)
        }
        nm.createNotificationChannel(channel)
    }

    fun showIncomingInviteNotification(context: Context, invite: IncomingRoomInvite) {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        ensureChannel(appCtx)
        val notifId = notificationIdForRoom(invite.roomCode)
        val sender = invite.fromName.trim().ifBlank { "Friend" }

        val joinIntent = Intent(appCtx, MainActivity::class.java).apply {
            action = ACTION_JOIN_INVITE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ROOM_CODE, invite.roomCode)
            putExtra(EXTRA_FROM_EMAIL, invite.fromEmail)
            putExtra(EXTRA_FROM_NAME, sender)
            putExtra(EXTRA_INVITE_ID, invite.inviteId)
            putExtra(EXTRA_NOTIF_ID, notifId)
            putExtra(EXTRA_IS_GROUP, invite.isGroup)
        }
        val joinPi = PendingIntent.getActivity(
            appCtx,
            notifId * 4,
            joinIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val fullScreenIntent = Intent(appCtx, com.watchparty.app.feature.calling.IncomingInviteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ROOM_CODE, invite.roomCode)
            putExtra(EXTRA_FROM_EMAIL, invite.fromEmail)
            putExtra(EXTRA_FROM_NAME, sender)
            putExtra(EXTRA_INVITE_ID, invite.inviteId)
            putExtra(EXTRA_NOTIF_ID, notifId)
            putExtra(EXTRA_IS_GROUP, invite.isGroup)
        }
        val fullScreenPi = PendingIntent.getActivity(
            appCtx,
            notifId * 4 + 2,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val cancelIntent = Intent(appCtx, InviteActionReceiver::class.java).apply {
            action = ACTION_CANCEL_INVITE
            putExtra(EXTRA_ROOM_CODE, invite.roomCode)
            putExtra(EXTRA_FROM_EMAIL, invite.fromEmail)
            putExtra(EXTRA_FROM_NAME, sender)
            putExtra(EXTRA_INVITE_ID, invite.inviteId)
            putExtra(EXTRA_NOTIF_ID, notifId)
            putExtra(EXTRA_IS_GROUP, invite.isGroup)
        }
        val cancelPi = PendingIntent.getBroadcast(
            appCtx,
            notifId * 4 + 1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watchparty)
            .setColor(0xFF00A884.toInt())
            .setContentTitle("$sender invited you to Watch Party")
            .setContentText("Tap Join to enter the synced room")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000L)
            .setContentIntent(joinPi)

        if (!AppSettingsStore.inviteRingtoneEnabledFlow.value) {
            builder.setSilent(true)
        } else {
            builder.setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)
        }

        val canFullScreen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = appCtx.getSystemService(NotificationManager::class.java)
            nm?.canUseFullScreenIntent() == true
        } else {
            true
        }
        if (canFullScreen) {
            builder.setFullScreenIntent(fullScreenPi, true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canFullScreen) {
            val caller = Person.Builder().setName(sender).setImportant(true).build()
            builder.setStyle(
                NotificationCompat.CallStyle.forIncomingCall(caller, cancelPi, joinPi),
            )
        } else {
            builder.addAction(0, "Join", joinPi)
            builder.addAction(0, "Decline", cancelPi)
        }
        val notification = builder.build()

        try {
            NotificationManagerCompat.from(appCtx).notify(notifId, notification)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to post invite notification", t)
        }
    }

    fun cancelNotification(context: Context, roomCode: String) {
        if (roomCode.isBlank()) return
        try {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(notificationIdForRoom(roomCode))
        } catch (_: Throwable) {
        }
    }

    fun cancelNotificationById(context: Context, notifId: Int) {
        if (notifId <= 0) return
        try {
            NotificationManagerCompat.from(context.applicationContext).cancel(notifId)
        } catch (_: Throwable) {
        }
    }
}

class InviteActionReceiver : BroadcastReceiver() {

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != RoomInviteNotifier.ACTION_CANCEL_INVITE) return
        val roomCode = intent.getStringExtra(RoomInviteNotifier.EXTRA_ROOM_CODE).orEmpty().trim().uppercase()
        val fromEmail = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_EMAIL).orEmpty().trim().lowercase()
        val inviteId = intent.getStringExtra(RoomInviteNotifier.EXTRA_INVITE_ID).orEmpty().trim()
        val isGroup = intent.getBooleanExtra(RoomInviteNotifier.EXTRA_IS_GROUP, false)
        val notifId = intent.getIntExtra(
            RoomInviteNotifier.EXTRA_NOTIF_ID,
            if (roomCode.isNotBlank()) RoomInviteNotifier.notificationIdForRoom(roomCode) else 0,
        )

        RoomInviteNotifier.cancelNotificationById(context, notifId)
        if (roomCode.isNotBlank()) {
            RoomInviteNotifier.cancelNotification(context, roomCode)
        }
        RoomInviteNotifier.onRemoteInviteCancelled?.invoke(roomCode, inviteId)

        if (roomCode.isBlank()) return
        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                val resolvedGroup = isGroup || try {
                    WatchPartyDb.get(appCtx).loadGroupRooms().any { it.roomCode.equals(roomCode, ignoreCase = true) }
                } catch (_: Throwable) {
                    false
                }
                try {
                    WatchPartyDb.get(appCtx).insertCallLog(
                        roomCode = roomCode,
                        peerName = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_NAME).orEmpty().ifBlank { "Friend" },
                        peerEmail = if (resolvedGroup) "" else fromEmail,
                        direction = CallDirection.MISSED,
                        startedAtMs = System.currentTimeMillis(),
                        durationSec = 0,
                        kind = if (resolvedGroup) "GROUP" else "INVITE",
                    )
                } catch (_: Throwable) {
                }
                withTimeoutOrNull(7_000L) {
                    GoogleSyncManager.respondToInviteStandalone(
                        context = appCtx,
                        roomCode = roomCode,
                        friendEmail = fromEmail,
                        accepted = false,
                        isGroup = resolvedGroup,
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}

@Composable
fun IncomingInviteBanner(
    invite: IncomingRoomInvite?,
    darkTheme: Boolean,
    onJoin: (IncomingRoomInvite) -> Unit,
    onCancel: (IncomingRoomInvite) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = invite != null,
        enter = slideInVertically(
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ) { -it - 40 } + fadeIn(),
        exit = slideOutVertically { -it - 40 } + fadeOut(),
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        val current = invite ?: return@AnimatedVisibility
        val cardShape = RoundedCornerShape(22.dp)
        val borderColor = Wa.Accent.copy(alpha = if (darkTheme) 0.42f else 0.34f)
        val titleColor = if (darkTheme) Wa.DarkText else Wa.Ink
        val subtitleColor = if (darkTheme) Wa.DarkMuted else Wa.Muted
        val cancelBg = if (darkTheme) IosGlass.DarkGlassElevated else Wa.LightField
        val cancelText = if (darkTheme) Wa.DarkMuted else Wa.Muted

        val initials = current.fromName
            .trim()
            .split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifBlank { "WP" }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(16.dp, cardShape, ambientColor = Color.Black.copy(alpha = 0.28f))
                .iosGlassSurface(
                    shape = cardShape,
                    dark = darkTheme,
                    accentBorder = borderColor,
                    strong = true,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(HyperSquircleShape)
                        .background(Brush.linearGradient(listOf(Wa.Accent, Wa.AccentDeep)))
                        .border(0.75.dp, Color(0x38FFFFFF), HyperSquircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initials,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${current.fromName} invited you",
                        color = titleColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Join the Watch Party room to watch and listen together",
                        color = subtitleColor,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(cancelBg)
                        .border(0.75.dp, if (darkTheme) Wa.DarkLine else Wa.LightLine, RoundedCornerShape(14.dp))
                        .hyperClickable(onClick = { onCancel(current) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.action_decline),
                        color = Wa.Red,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1.25f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Wa.Green)
                        .hyperClickable(onClick = { onJoin(current) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.action_join),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}
