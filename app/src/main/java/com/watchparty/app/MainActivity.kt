package com.watchparty.app

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import com.watchparty.app.core.security.AppLockManager
import com.watchparty.app.feature.home.AppLockOverlayScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.watchparty.app.core.push.WatchPartyFirebase
import com.watchparty.app.core.voice.AdminLiveTalkManager
import com.watchparty.app.core.voice.AdminLiveTalkRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : FragmentActivity() {

    companion object {
        private const val ACTION_PIP_CONTROL = "com.watchparty.app.action.PIP_CONTROL"
        private const val EXTRA_PIP_CMD = "pip_cmd"
        private const val PIP_CMD_TOGGLE_PLAY = "toggle_play"
        private const val PIP_CMD_NEXT = "next"
        private const val PIP_CMD_TOGGLE_MIC = "toggle_mic"
    }

    private val pipModeFlow = MutableStateFlow(false)
    private val isForegroundFlow = MutableStateFlow(false)
    private val pendingInviteJoinFlow = MutableStateFlow<IncomingRoomInvite?>(null)
    private val pendingOpenRoomCodeFlow = MutableStateFlow<String?>(null)
    private val appLockErrorFlow = MutableStateFlow<String?>(null)
    private var coldLockChecked = false

    @Volatile
    private var activeRoomController: RoomPlaybackController? = null

    @Volatile
    private var pipEligible = false

    @Volatile
    private var pipAspect = Rational(16, 9)

    @Volatile
    private var pipPaused = true

    @Volatile
    private var pipHasNext = false

    @Volatile
    private var pipVoiceActive = false

    @Volatile
    private var pipVoiceMuted = false

    private var pipReceiverRegistered = false
    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_CONTROL) return
            val ctrl = activeRoomController ?: return
            when (intent.getStringExtra(EXTRA_PIP_CMD)) {
                PIP_CMD_TOGGLE_PLAY -> ctrl.togglePlay()
                PIP_CMD_NEXT -> ctrl.handleNext()
                PIP_CMD_TOGGLE_MIC -> {
                    val vmVoice = ctrl.voiceManager
                    if (vmVoice.voiceEnabled) {
                        vmVoice.toggleMute()
                    }
                }
            }
        }
    }

    private var askedNotifPerm = false
    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun attachBaseContext(newBase: Context) {
        val tag = com.watchparty.app.core.i18n.LocaleHelper.readMirror(newBase)
        super.attachBaseContext(com.watchparty.app.core.i18n.LocaleHelper.wrapContext(newBase, tag))
    }

    private fun handleInviteIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action != RoomInviteNotifier.ACTION_JOIN_INVITE) {
            val chatRoomCode = intent.getStringExtra(RoomInviteNotifier.EXTRA_ROOM_CODE).orEmpty().trim().uppercase()
            if (chatRoomCode.length == 12) {
                intent.removeExtra(RoomInviteNotifier.EXTRA_ROOM_CODE)
                pendingOpenRoomCodeFlow.value = chatRoomCode
            }
            return
        }
        val roomCode = intent.getStringExtra(RoomInviteNotifier.EXTRA_ROOM_CODE).orEmpty().trim().uppercase()
        val fromEmail = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_EMAIL).orEmpty().trim().lowercase()
        val fromName = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_NAME).orEmpty().trim().ifBlank { "Friend" }
        val inviteId = intent.getStringExtra(RoomInviteNotifier.EXTRA_INVITE_ID).orEmpty().trim()
        val isGroup = intent.getBooleanExtra(RoomInviteNotifier.EXTRA_IS_GROUP, false)
        val notifId = intent.getIntExtra(RoomInviteNotifier.EXTRA_NOTIF_ID, 0)
        if (notifId > 0) RoomInviteNotifier.cancelNotificationById(this, notifId)
        if (roomCode.length == 12) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                try {
                    setShowWhenLocked(true)
                    setTurnScreenOn(true)
                } catch (_: Throwable) {
                }
            }
            RoomInviteNotifier.cancelNotification(this, roomCode)
            pendingInviteJoinFlow.value = IncomingRoomInvite(
                inviteId = inviteId,
                roomCode = roomCode,
                fromEmail = fromEmail,
                fromName = fromName,
                inviteAtMs = System.currentTimeMillis(),
                isGroup = isGroup,
            )
        }
        intent.action = Intent.ACTION_MAIN
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleInviteIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        isForegroundFlow.value = true
        com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(this)
        com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(this)
        com.watchparty.app.core.sync.DeviceHeartbeatWorker.schedulePeriodic(this)
        com.watchparty.app.core.keepalive.PresenceService.start(this)
        AppLockManager.onAppResumed(
            context = this,
            enabled = AppSettingsStore.appLockEnabledFlow.value,
            timeoutSec = AppSettingsStore.appLockTimeoutSecFlow.value,
        )
    }

    override fun onPause() {
        isForegroundFlow.value = false
        AppLockManager.onAppBackgrounded()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(this)
        com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(this)
        com.watchparty.app.core.sync.DeviceHeartbeatWorker.schedulePeriodic(this)
        com.watchparty.app.core.keepalive.PresenceService.start(this)
    }

    private fun enableHighRefreshRateIfSupported() {
        try {
            val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val currentMode = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
            if (bestMode != null && bestMode.refreshRate > currentMode.refreshRate + 1f) {
                val lp = window.attributes
                lp.preferredDisplayModeId = bestMode.modeId
                window.attributes = lp
            }
        } catch (_: Throwable) {
        }
    }

    private fun safePipRatio(w: Int, h: Int): Rational {
        if (w <= 0 || h <= 0) return Rational(16, 9)
        val aspect = w.toFloat() / h.toFloat()
        return when {
            aspect < 0.45f -> Rational(9, 20)
            aspect > 2.35f -> Rational(235, 100)
            else -> Rational(w, h)
        }
    }

    private fun buildPipRemoteActions(): List<RemoteAction> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyList()
        val actions = ArrayList<RemoteAction>(3)
        fun makeAction(reqCode: Int, cmd: String, iconRes: Int, title: String): RemoteAction {
            val intent = Intent(ACTION_PIP_CONTROL)
                .setPackage(packageName)
                .putExtra(EXTRA_PIP_CMD, cmd)
            val pi = PendingIntent.getBroadcast(
                this,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return RemoteAction(Icon.createWithResource(this, iconRes), title, title, pi)
        }
        // 1. Play / Pause (synced to room)
        actions.add(
            makeAction(
                reqCode = 901,
                cmd = PIP_CMD_TOGGLE_PLAY,
                iconRes = if (pipPaused) R.drawable.ic_pip_play else R.drawable.ic_pip_pause,
                title = if (pipPaused) "Play" else "Pause",
            ),
        )
        // 2. Skip Next (when queue has upcoming videos)
        if (pipHasNext) {
            actions.add(
                makeAction(
                    reqCode = 902,
                    cmd = PIP_CMD_NEXT,
                    iconRes = R.drawable.ic_pip_next,
                    title = "Next",
                ),
            )
        }
        // 3. Voice Mic Mute / Unmute (when voice call is active)
        if (pipVoiceActive) {
            actions.add(
                makeAction(
                    reqCode = 903,
                    cmd = PIP_CMD_TOGGLE_MIC,
                    iconRes = if (pipVoiceMuted) R.drawable.ic_pip_mic_off else R.drawable.ic_pip_mic_on,
                    title = if (pipVoiceMuted) "Unmute Mic" else "Mute Mic",
                ),
            )
        }
        return actions
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(pipAspect)
            .setActions(buildPipRemoteActions())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(pipEligible)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    fun tryEnterPipMode(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val params = buildPipParams() ?: return false
            enterPictureInPictureMode(params)
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateAutoPipParam(
        eligible: Boolean,
        w: Int,
        h: Int,
        paused: Boolean,
        hasNext: Boolean,
        voiceActive: Boolean,
        voiceMuted: Boolean,
    ) {
        pipEligible = eligible
        pipAspect = safePipRatio(w, h)
        pipPaused = paused
        pipHasNext = hasNext
        pipVoiceActive = voiceActive
        pipVoiceMuted = voiceMuted
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || isInPictureInPictureMode)) {
            try {
                val params = buildPipParams() ?: return
                setPictureInPictureParams(params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (askedNotifPerm || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifPerm = true
            return
        }
        // Never compete with the room's in-flight microphone / Bluetooth permission dialog.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        askedNotifPerm = true
        try {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Throwable) {
            askedNotifPerm = false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pipEligible && Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S) {
            tryEnterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipModeFlow.value = isInPictureInPictureMode
    }

    override fun onDestroy() {
        if (pipReceiverRegistered) {
            pipReceiverRegistered = false
            try {
                unregisterReceiver(pipControlReceiver)
            } catch (_: Throwable) {
            }
        }
        activeRoomController = null
        VoiceForegroundService.onToggleMuteFromNotification = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!pipReceiverRegistered) {
            try {
                ContextCompat.registerReceiver(
                    this,
                    pipControlReceiver,
                    IntentFilter(ACTION_PIP_CONTROL),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                pipReceiverRegistered = true
            } catch (_: Throwable) {
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        enableHighRefreshRateIfSupported()
        RoomInviteNotifier.ensureChannel(this)
        VoiceForegroundService.onToggleMuteFromNotification = {
            if (AdminLiveTalkManager.state.value.active) {
                AdminLiveTalkManager.toggleSelfMute(WatchPartyFirebase.firestore(this))
            } else {
                activeRoomController?.voiceManager?.let { vmVoice ->
                    if (vmVoice.voiceEnabled) vmVoice.toggleMute()
                }
            }
        }
        handleInviteIntent(intent)

        setContent {
            val vm: MainViewModel = viewModel()
            val screen by vm.screen.collectAsState()
            val activeRoom by vm.activeRoom.collectAsState()
            val currentVideoId by vm.currentVideoId.collectAsState()
            val googleAccount by vm.googleAccount.collectAsState()
            val updateState by vm.updateState.collectAsState()
            val adminControlState by vm.adminControlState.collectAsState()
            val incomingInvite by vm.incomingInvite.collectAsState()
            val openChatNonce by vm.openChatNonce.collectAsState()
            val pendingInviteJoin by pendingInviteJoinFlow.collectAsState()
            val pendingOpenRoomCode by pendingOpenRoomCodeFlow.collectAsState()
            val savedFriends by vm.savedFriends.collectAsState()
            val groupRooms by vm.groupRooms.collectAsState()
            val inPipMode by pipModeFlow.collectAsState()
            val settingsLoaded by vm.settingsLoadedFlow.collectAsState()
            val themeMode by vm.themeModeFlow.collectAsState()
            val appLockEnabled by vm.appLockEnabledFlow.collectAsState()
            val appLockLocked by AppLockManager.lockedFlow.collectAsState()
            val appLockError by appLockErrorFlow.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val resolvedDark = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                else -> systemDark
            }

            LaunchedEffect(settingsLoaded, appLockEnabled) {
                if (settingsLoaded && !coldLockChecked) {
                    coldLockChecked = true
                    AppLockManager.markLockedIfEnabled(this@MainActivity, appLockEnabled)
                }
            }

            fun triggerAppUnlock() {
                appLockErrorFlow.value = null
                AppLockManager.authenticate(this@MainActivity) { ok, err ->
                    if (!ok) appLockErrorFlow.value = err
                }
            }

            LaunchedEffect(appLockLocked) {
                if (appLockLocked) triggerAppUnlock()
            }

            val remoteSettings = adminControlState.remoteSettings
            val isAnyAdmin = updateState.isAdmin || adminControlState.isAdmin
            val isBlockedUser = googleAccount.signedIn &&
                adminControlState.myBlockInfo != null &&
                !adminControlState.isPrimaryAdmin
            val isMaintenanceLocked = googleAccount.signedIn &&
                remoteSettings.maintenanceEnabled &&
                !isAnyAdmin
            val isForceUpdateLocked = googleAccount.signedIn &&
                remoteSettings.minSupportedVersionCode > 0 &&
                updateState.currentVersionCode < remoteSettings.minSupportedVersionCode &&
                !isAnyAdmin
            val gateActive = isBlockedUser || isMaintenanceLocked || isForceUpdateLocked

            val controller = activeRoom?.let { room ->
                remember(room.code) {
                    RoomPlaybackController(
                        context = this@MainActivity,
                        vm = vm,
                        roomCode = room.code,
                        myDisplayName = room.name,
                    )
                }.also { it.myDisplayName = room.name }
            }

            if (controller != null) {
                DisposableEffect(controller) {
                    onDispose { controller.destroy() }
                }
                if (!gateActive) {
                    RoomSyncEffects(controller)
                }
            }

            LaunchedEffect(gateActive, activeRoom?.code) {
                if (gateActive && activeRoom != null) {
                    vm.leaveRoom()
                }
            }

            LaunchedEffect(openChatNonce, controller) {
                if (openChatNonce > 0 && controller != null) {
                    controller.isFullscreen = false
                    controller.tab = 1
                }
            }

            val policyReady = adminControlState.policyLoaded &&
                adminControlState.policyLoadedUid == googleAccount.uid
            LaunchedEffect(pendingInviteJoin, googleAccount.signedIn, googleAccount.email, settingsLoaded, policyReady, gateActive) {
                val invite = pendingInviteJoin ?: return@LaunchedEffect
                if (googleAccount.signedIn && googleAccount.email.isNotBlank() && settingsLoaded && policyReady) {
                    pendingInviteJoinFlow.value = null
                    if (!gateActive) {
                        vm.acceptIncomingInvite(invite)
                    }
                }
            }

            LaunchedEffect(pendingOpenRoomCode, googleAccount.signedIn, googleAccount.email, settingsLoaded, policyReady, gateActive, savedFriends, groupRooms) {
                val code = pendingOpenRoomCode ?: return@LaunchedEffect
                if (googleAccount.signedIn && googleAccount.email.isNotBlank() && settingsLoaded && policyReady) {
                    if (gateActive) {
                        pendingOpenRoomCodeFlow.value = null
                    } else if (vm.openRoomByCodeIfKnown(code)) {
                        pendingOpenRoomCodeFlow.value = null
                    }
                }
            }

            val isForeground by isForegroundFlow.collectAsState()

            LaunchedEffect(googleAccount.signedIn, googleAccount.uid, isForeground) {
                if (googleAccount.signedIn && googleAccount.uid.isNotBlank() && isForeground) {
                    vm.registerDeviceInstall(force = true)
                    vm.refreshAppPolicy()
                    while (true) {
                        delay(75_000L)
                        vm.registerDeviceInstall(force = false)
                    }
                }
            }

            val videoQueue by vm.videoQueue.collectAsState()
            val aspectW = controller?.videoAspectNum ?: 16
            val aspectH = controller?.videoAspectDen ?: 9
            val ctrlPaused = controller?.paused ?: true
            val ctrlShowReplay = controller?.showReplay ?: false
            val ctrlVoiceActive = controller?.voiceManager?.voiceEnabled ?: false
            val ctrlVoiceMuted = controller?.voiceManager?.selfMuted ?: false
            val hasNextTrack = videoQueue.isNotEmpty()
            val onVideoScreen = !gateActive && screen is Screen.Room && currentVideoId.isNotBlank() && controller?.tab == 1
            val autoPipEligible = onVideoScreen && !ctrlPaused && !ctrlShowReplay
            val liveTalk by vm.adminLiveTalkState.collectAsState()
            val targetMicLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) {
                    vm.retryTargetLiveMic()
                }
            }
            val targetCamLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) {
                    vm.toggleAdminLiveTalkVideo()
                }
            }
            val requestToggleTargetVideo: () -> Unit = {
                if (liveTalk.localVideoOn) {
                    vm.toggleAdminLiveTalkVideo()
                } else {
                    val hasCam = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.CAMERA,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasCam) {
                        vm.toggleAdminLiveTalkVideo()
                    } else {
                        targetCamLauncher.launch(Manifest.permission.CAMERA)
                    }
                }
            }
            LaunchedEffect(liveTalk.active) {
                if (liveTalk.active && controller?.voiceManager?.voiceEnabled == true) {
                    controller.voiceManager.setVoiceCallEnabled(false)
                }
            }
            LaunchedEffect(isForeground, liveTalk.localVideoOn) {
                if (!isForeground && liveTalk.localVideoOn) {
                    vm.onAdminLiveTalkBackgrounded()
                }
            }
            LaunchedEffect(isForeground, liveTalk.active, liveTalk.role, liveTalk.micBlockedInBackground) {
                if (isForeground &&
                    liveTalk.active &&
                    liveTalk.role == AdminLiveTalkRole.TARGET &&
                    liveTalk.micBlockedInBackground
                ) {
                    vm.retryTargetLiveMic()
                }
            }
            LaunchedEffect(controller) {
                activeRoomController = controller
            }
            LaunchedEffect(
                activeRoom,
                autoPipEligible,
                currentVideoId,
                aspectW,
                aspectH,
                ctrlPaused,
                ctrlShowReplay,
                hasNextTrack,
                ctrlVoiceActive,
                ctrlVoiceMuted,
                inPipMode,
                googleAccount.signedIn,
            ) {
                updateAutoPipParam(
                    eligible = autoPipEligible,
                    w = aspectW,
                    h = aspectH,
                    paused = ctrlPaused,
                    hasNext = hasNextTrack,
                    voiceActive = ctrlVoiceActive,
                    voiceMuted = ctrlVoiceMuted,
                )
                if (googleAccount.signedIn || (activeRoom != null && currentVideoId.isNotBlank())) {
                    ensureNotificationPermissionIfNeeded()
                }
            }

            WatchPartyTheme(darkTheme = resolvedDark) {
                when {
                    appLockLocked -> {
                        AppLockOverlayScreen(
                            errorMessage = appLockError,
                            onUnlockClick = { triggerAppUnlock() },
                        )
                    }

                    isBlockedUser -> {
                        val info = adminControlState.myBlockInfo!!
                        AccountBlockedScreen(
                            blockInfo = info,
                            onSignOut = { vm.signOutGoogle(this@MainActivity) },
                        )
                    }

                    isMaintenanceLocked -> {
                        MaintenanceGateScreen(
                            message = remoteSettings.maintenanceMessage,
                            onRetry = { vm.refreshAppPolicy(forceServer = true) },
                        )
                    }

                    isForceUpdateLocked -> {
                        ForceUpdateGateScreen(
                            minBuild = remoteSettings.minSupportedVersionCode,
                            updateState = updateState,
                            onDownload = { rel -> vm.startAppUpdateDownload(this@MainActivity, rel) },
                            onInstallReady = { vm.installDownloadedUpdate(this@MainActivity) },
                            onOpenBrowser = { rel -> vm.openUpdateInBrowser(this@MainActivity, rel) },
                            onRefresh = {
                                vm.checkForUpdates(manual = true)
                                vm.refreshAppPolicy(forceServer = true)
                            },
                        )
                    }

                    inPipMode && screen !is Screen.Room && controller != null && currentVideoId.isNotBlank() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                        ) {
                            PlayerSurfaceHost(
                                player = controller.player,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    else -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            AnimatedContent(
                                targetState = screen,
                                contentKey = {
                                    when (it) {
                                        is Screen.Room -> "room-${it.code}"
                                        is Screen.Admin -> "admin"
                                        is Screen.Home -> "home"
                                    }
                                },
                                transitionSpec = {
                                    val slideSpring = spring<IntOffset>(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    )
                                    val scaleSpring = spring<Float>(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    )
                                    if (targetState !is Screen.Home) {
                                        (slideInHorizontally(slideSpring) { it / 4 } +
                                            fadeIn(tween(220)) +
                                            scaleIn(scaleSpring, initialScale = 0.96f))
                                            .togetherWith(
                                                slideOutHorizontally(slideSpring) { -it / 6 } +
                                                    fadeOut(tween(180)) +
                                                    scaleOut(scaleSpring, targetScale = 0.97f),
                                            )
                                    } else {
                                        (slideInHorizontally(slideSpring) { -it / 5 } +
                                            fadeIn(tween(220)) +
                                            scaleIn(scaleSpring, initialScale = 0.97f))
                                            .togetherWith(
                                                slideOutHorizontally(slideSpring) { it / 4 } +
                                                    fadeOut(tween(180)) +
                                                    scaleOut(scaleSpring, targetScale = 0.96f),
                                            )
                                    }
                                },
                                label = "screenTransition",
                            ) { s ->
                                when (s) {
                                    is Screen.Home -> HomeScreen(
                                        vm = vm,
                                        activeRoom = activeRoom,
                                        activeController = controller,
                                    )
                                    is Screen.Admin -> AdminScreen(
                                        vm = vm,
                                        onBack = { vm.closeAdminDashboard() },
                                    )
                                    is Screen.Room -> {
                                        val c = controller
                                        if (c != null) {
                                            RoomScreen(
                                                vm = vm,
                                                controller = c,
                                                roomTitle = s.title,
                                                inPipMode = inPipMode,
                                                onEnterPip = { tryEnterPipMode() },
                                            )
                                        } else {
                                            HomeScreen(vm = vm)
                                        }
                                    }
                                }
                            }

                            if (!inPipMode && screen !is Screen.Admin) {
                                IncomingInviteBanner(
                                    invite = incomingInvite,
                                    darkTheme = resolvedDark,
                                    onJoin = { invite -> vm.acceptIncomingInvite(invite) },
                                    onCancel = { invite -> vm.declineIncomingInvite(invite) },
                                    modifier = Modifier.align(Alignment.TopCenter),
                                )
                            }

                            val isLiveVideoMode = liveTalk.active && (
                                liveTalk.localVideoOn ||
                                    liveTalk.remoteVideoActive ||
                                    liveTalk.peerVideoOn
                                )
                            val showFullScreenVideo = !inPipMode &&
                                isLiveVideoMode &&
                                !liveTalk.videoMinimized
                            val showLiveTalkBanner = !inPipMode &&
                                liveTalk.active &&
                                incomingInvite == null &&
                                !showFullScreenVideo &&
                                (screen !is Screen.Admin || liveTalk.role == AdminLiveTalkRole.TARGET)
                            AnimatedVisibility(
                                visible = showLiveTalkBanner,
                                enter = slideInVertically { -it - 40 } + fadeIn(),
                                exit = slideOutVertically { -it - 40 } + fadeOut(),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                val accent = if (liveTalk.remoteJoined || liveTalk.connected) {
                                    Color(0xFF25D366)
                                } else {
                                    Color(0xFF38BDF8)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(if (resolvedDark) Color(0xF5141E22) else Color(0xFAFFFFFF))
                                        .border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(18.dp))
                                        .clickable(enabled = isLiveVideoMode) {
                                            vm.setAdminLiveTalkVideoMinimized(false)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(accent.copy(alpha = 0.18f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isLiveVideoMode) {
                                            CameraVectorIcon(
                                                color = accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        } else {
                                            MicVectorIcon(
                                                color = accent,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${liveTalk.peerName.ifBlank { "Admin" }} · ${if (isLiveVideoMode) "Live Video" else "Live Talk"}",
                                            color = if (resolvedDark) Color.White else Wa.Ink,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (isLiveVideoMode) {
                                                "Tap to open full screen"
                                            } else {
                                                liveTalk.statusText.ifBlank { "2-way live voice" }
                                            },
                                            color = if (liveTalk.remoteSpeaking) accent else if (resolvedDark) Wa.DarkMuted else Wa.Muted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = if (isLiveVideoMode) {
                                            "Open"
                                        } else if (liveTalk.localVideoOn) {
                                            "Cam Off"
                                        } else {
                                            "Video"
                                        },
                                        color = if (isLiveVideoMode || liveTalk.localVideoOn) Color(0xFF25D366) else Color(0xFF38BDF8),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(
                                                (if (isLiveVideoMode || liveTalk.localVideoOn) Color(0xFF25D366) else Color(0xFF38BDF8))
                                                    .copy(alpha = 0.15f),
                                            )
                                            .clickable {
                                                if (isLiveVideoMode) {
                                                    vm.setAdminLiveTalkVideoMinimized(false)
                                                } else {
                                                    requestToggleTargetVideo()
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                    )
                                    if (liveTalk.role == AdminLiveTalkRole.TARGET &&
                                        ContextCompat.checkSelfPermission(
                                            this@MainActivity,
                                            Manifest.permission.RECORD_AUDIO,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        Text(
                                            text = "Allow Mic",
                                            color = Color(0xFF38BDF8),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color(0xFF38BDF8).copy(alpha = 0.15f))
                                                .clickable { targetMicLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                        )
                                    } else {
                                        Text(
                                            text = if (liveTalk.selfMuted) "Unmute" else "Mute",
                                            color = if (liveTalk.selfMuted) Color(0xFFFFB74D) else Color(0xFF38BDF8),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    (if (liveTalk.selfMuted) Color(0xFFFFB74D) else Color(0xFF38BDF8))
                                                        .copy(alpha = 0.15f),
                                                )
                                                .clickable { vm.toggleAdminLiveTalkMute() }
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                        )
                                    }
                                    Text(
                                        text = "End",
                                        color = Color(0xFFFF6B6B),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFFFF6B6B).copy(alpha = 0.15f))
                                            .clickable { vm.endAdminLiveTalk() }
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = showFullScreenVideo,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                FullScreenVideoCallOverlay(
                                    liveTalkState = liveTalk,
                                    onMinimize = { vm.setAdminLiveTalkVideoMinimized(true) },
                                    onToggleMute = { vm.toggleAdminLiveTalkMute() },
                                    onToggleVideo = requestToggleTargetVideo,
                                    onToggleSpeaker = { vm.toggleAdminLiveTalkSpeaker() },
                                    onFlipCamera = { vm.switchAdminLiveTalkCamera() },
                                    onSelectQuality = { vm.setAdminLiveVideoQuality(it) },
                                    onEndCall = { vm.endAdminLiveTalk() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
