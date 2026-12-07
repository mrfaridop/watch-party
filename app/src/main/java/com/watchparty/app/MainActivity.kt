package com.watchparty.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val pipModeFlow = MutableStateFlow(false)

    @Volatile
    private var pipEligible = false

    @Volatile
    private var pipAspect = Rational(16, 9)

    private var askedNotifPerm = false
    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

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

        setContent {
            val vm: MainViewModel = viewModel()
            val screen by vm.screen.collectAsState()
            val activeRoom by vm.activeRoom.collectAsState()
            val currentVideoId by vm.currentVideoId.collectAsState()
            val inPipMode by pipModeFlow.collectAsState()

            val controller = activeRoom?.let { room ->
                remember(room.code) {
                    RoomPlaybackController(
                        context = this@MainActivity,
                        vm = vm,
                        roomCode = room.code,
                        myDisplayName = room.name,
                    )
                }
            }

            if (controller != null) {
                DisposableEffect(controller) {
                    onDispose { controller.destroy() }
                }
                RoomSyncEffects(controller)
            }

            val aspectW = controller?.videoAspectNum ?: 16
            val aspectH = controller?.videoAspectDen ?: 9
            val onVideoScreen = screen is Screen.Room && currentVideoId.isNotBlank() && controller?.tab == 1
            LaunchedEffect(activeRoom, onVideoScreen, currentVideoId, aspectW, aspectH) {
                updateAutoPipParam(onVideoScreen, aspectW, aspectH)
                if (activeRoom != null && currentVideoId.isNotBlank()) {
                    ensureNotificationPermissionIfNeeded()
                }
            }

            WatchPartyTheme(darkTheme = screen is Screen.Room) {
                if (inPipMode && screen !is Screen.Room && controller != null && currentVideoId.isNotBlank()) {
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
                } else {
                    AnimatedContent(
                        targetState = screen,
                        contentKey = { if (it is Screen.Room) "room-${it.code}" else "home" },
                        transitionSpec = {
                            if (targetState is Screen.Room) {
                                (slideInHorizontally(tween(220)) { it / 5 } + fadeIn(tween(220)))
                                    .togetherWith(slideOutHorizontally(tween(180)) { -it / 6 } + fadeOut(tween(180)))
                            } else {
                                (slideInHorizontally(tween(220)) { -it / 5 } + fadeIn(tween(220)))
                                    .togetherWith(slideOutHorizontally(tween(180)) { it / 6 } + fadeOut(tween(180)))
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
                }
            }
        }
    }
}
