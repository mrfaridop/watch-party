package com.watchparty.app.feature.calling

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.watchparty.app.AppSettingsStore
import com.watchparty.app.HyperSquircleShape
import com.watchparty.app.IosGlass
import com.watchparty.app.IosGlassBackdrop
import com.watchparty.app.InviteActionReceiver
import com.watchparty.app.MainActivity
import com.watchparty.app.R
import com.watchparty.app.RoomInviteNotifier
import com.watchparty.app.Wa
import com.watchparty.app.core.calling.CallTonePlayer
import com.watchparty.app.iosGlassSurface

/**
 * Telecom-style full-screen lock-screen incoming call/invite UI.
 * Wakes the screen safely, rings & vibrates (respecting user settings), and routes Accept/Decline.
 */
class IncomingInviteActivity : ComponentActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var roomCode: String = ""
    private var fromEmail: String = ""
    private var fromName: String = "Friend"
    private var inviteId: String = ""
    private var notifId: Int = 0
    private var isGroup: Boolean = false
    private var prevCancelListener: ((String, String) -> Unit)? = null
    private var myCancelListener: ((String, String) -> Unit)? = null

    private val autoDismissRunnable = Runnable {
        if (roomCode.isNotBlank()) RoomInviteNotifier.cancelNotification(applicationContext, roomCode)
        finishQuietly()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setupLockScreenFlags()

        roomCode = intent.getStringExtra(RoomInviteNotifier.EXTRA_ROOM_CODE).orEmpty().trim().uppercase()
        fromEmail = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_EMAIL).orEmpty().trim().lowercase()
        fromName = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_NAME).orEmpty().trim().ifBlank { "Friend" }
        inviteId = intent.getStringExtra(RoomInviteNotifier.EXTRA_INVITE_ID).orEmpty().trim()
        isGroup = intent.getBooleanExtra(RoomInviteNotifier.EXTRA_IS_GROUP, false)
        notifId = intent.getIntExtra(
            RoomInviteNotifier.EXTRA_NOTIF_ID,
            if (roomCode.isNotBlank()) RoomInviteNotifier.notificationIdForRoom(roomCode) else 0,
        )

        if (roomCode.length != 12) {
            finishQuietly()
            return
        }

        val prev = RoomInviteNotifier.onRemoteInviteCancelled
        prevCancelListener = prev
        val listener: (String, String) -> Unit = { code, id ->
            prev?.invoke(code, id)
            if (code == roomCode && (inviteId.isBlank() || id == inviteId)) {
                handler.post { finishQuietly() }
            }
        }
        myCancelListener = listener
        RoomInviteNotifier.onRemoteInviteCancelled = listener

        startRingingIfAllowed()
        handler.postDelayed(autoDismissRunnable, 60_000L)

        val subtitle = getString(
            if (isGroup) R.string.incoming_group_invite_title else R.string.incoming_invite_title,
        )
        val acceptLabel = getString(R.string.action_join)
        val declineLabel = getString(R.string.action_decline)

        setContent {
            IncomingCallScreenUi(
                callerName = fromName,
                subtitle = subtitle,
                acceptLabel = acceptLabel,
                declineLabel = declineLabel,
                onAccept = { handleAccept() },
                onDecline = { handleDecline() },
            )
        }
    }

    private fun setupLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            try {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } catch (_: Throwable) {
            }
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun startRingingIfAllowed() {
        AppSettingsStore.init(applicationContext)
        if (!AppSettingsStore.inviteRingtoneEnabledFlow.value) return
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ringtone = RingtoneManager.getRingtone(applicationContext, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    isLooping = true
                }
                play()
            }
        } catch (_: Throwable) {
        }
        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            val pattern = longArrayOf(0L, 650L, 850L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, 0)
            }
        } catch (_: Throwable) {
        }
    }

    private fun stopRinging() {
        try {
            ringtone?.stop()
        } catch (_: Throwable) {
        }
        ringtone = null
        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
        vibrator = null
    }

    private fun handleAccept() {
        stopRinging()
        CallTonePlayer.playConnectedTone()
        RoomInviteNotifier.cancelNotificationById(this, notifId)
        RoomInviteNotifier.cancelNotification(this, roomCode)
        val joinIntent = Intent(this, MainActivity::class.java).apply {
            action = RoomInviteNotifier.ACTION_JOIN_INVITE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(RoomInviteNotifier.EXTRA_ROOM_CODE, roomCode)
            putExtra(RoomInviteNotifier.EXTRA_FROM_EMAIL, fromEmail)
            putExtra(RoomInviteNotifier.EXTRA_FROM_NAME, fromName)
            putExtra(RoomInviteNotifier.EXTRA_INVITE_ID, inviteId)
            putExtra(RoomInviteNotifier.EXTRA_NOTIF_ID, notifId)
            putExtra(RoomInviteNotifier.EXTRA_IS_GROUP, isGroup)
        }
        startActivity(joinIntent)
        finishQuietly()
    }

    private fun handleDecline() {
        stopRinging()
        CallTonePlayer.playEndTone()
        val cancelIntent = Intent(this, InviteActionReceiver::class.java).apply {
            action = RoomInviteNotifier.ACTION_CANCEL_INVITE
            putExtra(RoomInviteNotifier.EXTRA_ROOM_CODE, roomCode)
            putExtra(RoomInviteNotifier.EXTRA_FROM_EMAIL, fromEmail)
            putExtra(RoomInviteNotifier.EXTRA_FROM_NAME, fromName)
            putExtra(RoomInviteNotifier.EXTRA_INVITE_ID, inviteId)
            putExtra(RoomInviteNotifier.EXTRA_NOTIF_ID, notifId)
            putExtra(RoomInviteNotifier.EXTRA_IS_GROUP, isGroup)
        }
        sendBroadcast(cancelIntent)
        finishQuietly()
    }

    private fun finishQuietly() {
        handler.removeCallbacks(autoDismissRunnable)
        stopRinging()
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoDismissRunnable)
        stopRinging()
        if (RoomInviteNotifier.onRemoteInviteCancelled === myCancelListener) {
            RoomInviteNotifier.onRemoteInviteCancelled = prevCancelListener
        }
        myCancelListener = null
        prevCancelListener = null
        super.onDestroy()
    }
}

@Composable
private fun IncomingCallScreenUi(
    callerName: String,
    subtitle: String,
    acceptLabel: String,
    declineLabel: String,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val initials = callerName.trim().split(" ").filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifBlank { "WP" }
    val pulse = rememberInfiniteTransition(label = "incomingRing")
    val ringScale by pulse.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "ringScale",
    )
    val ringAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.08f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "ringAlpha",
    )

    Box(
        modifier = Modifier.fillMaxSize(),
    ) {
        IosGlassBackdrop(dark = true)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 32.dp, vertical = 40.dp),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .iosGlassSurface(
                            shape = CircleShape,
                            dark = true,
                            accentBorder = Wa.Accent.copy(alpha = 0.36f),
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = subtitle,
                        color = IosGlass.BlueIce,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = callerName,
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(48.dp))
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(164.dp)
                            .scale(ringScale)
                            .clip(CircleShape)
                            .background(Wa.Accent.copy(alpha = ringAlpha)),
                    )
                    Box(
                        modifier = Modifier
                            .size(124.dp)
                            .clip(HyperSquircleShape)
                            .background(Brush.linearGradient(listOf(Wa.Accent, Wa.AccentDeep)))
                            .border(1.5.dp, Color(0x44FFFFFF), HyperSquircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = initials,
                            color = Color.White,
                            fontSize = 42.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 28.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(IosGlass.Rose)
                            .border(1.dp, Color(0x44FFFFFF), CircleShape)
                            .clickable(onClick = onDecline),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = declineLabel,
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(declineLabel, color = Color.White.copy(alpha = 0.88f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(IosGlass.OnlineGreen)
                            .border(1.dp, Color(0x44FFFFFF), CircleShape)
                            .clickable(onClick = onAccept),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Call,
                            contentDescription = acceptLabel,
                            tint = Color.White,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(acceptLabel, color = Color.White.copy(alpha = 0.88f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
