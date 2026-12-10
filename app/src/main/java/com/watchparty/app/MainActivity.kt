package com.watchparty.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val pipModeFlow = MutableStateFlow(false)
    private val isForegroundFlow = MutableStateFlow(false)
    private val pendingInviteJoinFlow = MutableStateFlow<IncomingRoomInvite?>(null)

    @Volatile
    private var pipEligible = false

    @Volatile
    private var pipAspect = Rational(16, 9)

    private var askedNotifPerm = false
    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private fun handleInviteIntent(intent: Intent?) {
        if (intent?.action != RoomInviteNotifier.ACTION_JOIN_INVITE) return
        val roomCode = intent.getStringExtra(RoomInviteNotifier.EXTRA_ROOM_CODE).orEmpty().trim().uppercase()
        val fromEmail = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_EMAIL).orEmpty().trim().lowercase()
        val fromName = intent.getStringExtra(RoomInviteNotifier.EXTRA_FROM_NAME).orEmpty().trim().ifBlank { "Friend" }
        val inviteId = intent.getStringExtra(RoomInviteNotifier.EXTRA_INVITE_ID).orEmpty().trim()
        val notifId = intent.getIntExtra(RoomInviteNotifier.EXTRA_NOTIF_ID, 0)
        if (notifId > 0) RoomInviteNotifier.cancelNotificationById(this, notifId)
        if (roomCode.length == 12) {
            RoomInviteNotifier.cancelNotification(this, roomCode)
            pendingInviteJoinFlow.value = IncomingRoomInvite(
                inviteId = inviteId,
                roomCode = roomCode,
                fromEmail = fromEmail,
                fromName = fromName,
                inviteAtMs = System.currentTimeMillis(),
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
    }

    override fun onPause() {
        isForegroundFlow.value = false
        super.onPause()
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

    fun tryEnterPipMode(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val builder = PictureInPictureParams.Builder()
                .setAspectRatio(pipAspect)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setAutoEnterEnabled(pipEligible)
                builder.setSeamlessResizeEnabled(true)
            }
            enterPictureInPictureMode(builder.build())
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateAutoPipParam(eligible: Boolean, w: Int, h: Int) {
        pipEligible = eligible
        pipAspect = safePipRatio(w, h)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(pipAspect)
                    .setAutoEnterEnabled(eligible)
                    .setSeamlessResizeEnabled(true)
                    .build()
                setPictureInPictureParams(params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureNotificationPermissionIfNeeded() {
        if (askedNotifPerm || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        askedNotifPerm = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            try {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Throwable) {
            }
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        enableHighRefreshRateIfSupported()
        RoomInviteNotifier.ensureChannel(this)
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
            val inPipMode by pipModeFlow.collectAsState()
            val settingsLoaded by vm.settingsLoadedFlow.collectAsState()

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

            LaunchedEffect(pendingInviteJoin, googleAccount.signedIn, googleAccount.email, settingsLoaded) {
                val invite = pendingInviteJoin ?: return@LaunchedEffect
                if (googleAccount.signedIn && googleAccount.email.isNotBlank() && settingsLoaded) {
                    pendingInviteJoinFlow.value = null
                    vm.acceptIncomingInvite(invite)
                }
            }

            val isForeground by isForegroundFlow.collectAsState()

            LaunchedEffect(googleAccount.signedIn, googleAccount.uid, isForeground) {
                if (googleAccount.signedIn && googleAccount.uid.isNotBlank() && isForeground) {
                    vm.registerDeviceInstall()
                    vm.refreshAppPolicy()
                    while (true) {
                        delay(130_000L)
                        vm.registerDeviceInstall()
                    }
                }
            }

            val aspectW = controller?.videoAspectNum ?: 16
            val aspectH = controller?.videoAspectDen ?: 9
            val onVideoScreen = !gateActive && screen is Screen.Room && currentVideoId.isNotBlank() && controller?.tab == 1
            LaunchedEffect(activeRoom, onVideoScreen, currentVideoId, aspectW, aspectH, googleAccount.signedIn) {
                updateAutoPipParam(onVideoScreen, aspectW, aspectH)
                if (googleAccount.signedIn || (activeRoom != null && currentVideoId.isNotBlank())) {
                    ensureNotificationPermissionIfNeeded()
                }
            }

            WatchPartyTheme(darkTheme = screen is Screen.Room || screen is Screen.Admin || isBlockedUser || isMaintenanceLocked || isForceUpdateLocked) {
                when {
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
                            onRetry = { vm.refreshAppPolicy() },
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
                                vm.refreshAppPolicy()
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
                                    darkTheme = screen is Screen.Room,
                                    onJoin = { invite -> vm.acceptIncomingInvite(invite) },
                                    onCancel = { invite -> vm.declineIncomingInvite(invite) },
                                    modifier = Modifier.align(Alignment.TopCenter),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
