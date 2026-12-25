package com.watchparty.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.watchparty.app.core.db.CallDirection
import com.watchparty.app.core.drive.GoogleDriveManager
import com.watchparty.app.core.security.AppLockManager
import com.watchparty.app.feature.drive.GoogleDriveSheet
import com.watchparty.app.feature.home.GlobalStarredSheet
import com.watchparty.app.feature.home.HomeCallsTab
import com.watchparty.app.feature.home.HomeChatsTab
import com.watchparty.app.feature.home.HomeSettingsTab
import com.watchparty.app.feature.home.HomeTab
import com.watchparty.app.feature.home.HomeWatchTab
import com.watchparty.app.feature.home.WpBottomNavBar
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val HOME_LIVE_TTL_MS = 90_000L

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun HomeScreen(
    vm: MainViewModel,
    activeRoom: Screen.Room? = null,
    activeController: RoomPlaybackController? = null,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = remember(activity, context) {
        (activity as? LifecycleOwner) ?: (context as? LifecycleOwner)
    }
    val storedName by vm.savedNameFlow.collectAsState()
    val settingsLoaded by vm.settingsLoadedFlow.collectAsState()
    var name by remember { mutableStateOf(storedName.ifBlank { vm.savedName }) }
    LaunchedEffect(storedName) {
        if (name.isBlank() && storedName.isNotBlank()) {
            name = storedName
        }
    }
    var nowMs by remember { mutableLongStateOf(ServerClock.nowMs()) }
    var showUpdateDialog by remember { mutableStateOf(false) }

    val googleAccount by vm.googleAccount.collectAsState()
    val savedFriends by vm.savedFriends.collectAsState()
    val currentVideoId by vm.currentVideoId.collectAsState()
    val videoQueue by vm.videoQueue.collectAsState()
    val videoTitles by vm.videoTitles.collectAsState()
    val updateState by vm.updateState.collectAsState()
    val installedDevicesState by vm.installedDevicesState.collectAsState()
    val adminControlState by vm.adminControlState.collectAsState()
    val dismissedBroadcastId by vm.dismissedBroadcastId.collectAsState()
    val themeMode by vm.themeModeFlow.collectAsState()
    val chatWallpaperId by vm.chatWallpaperIdFlow.collectAsState()
    val appLockEnabled by vm.appLockEnabledFlow.collectAsState()
    val appLockTimeoutSec by vm.appLockTimeoutSecFlow.collectAsState()
    val readReceiptsEnabled by vm.readReceiptsEnabledFlow.collectAsState()
    val typingIndicatorsEnabled by vm.typingIndicatorsEnabledFlow.collectAsState()
    val shareCallStatusEnabled by vm.shareCallStatusEnabledFlow.collectAsState()
    val inviteRingtoneEnabled by vm.inviteRingtoneEnabledFlow.collectAsState()
    val appLanguage by vm.appLanguageFlow.collectAsState()
    val fcmStatus by vm.fcmStatusFlow.collectAsState()
    val outboxPendingCount by vm.outboxPendingCount.collectAsState()
    val groupRooms by vm.groupRooms.collectAsState()
    val roomMetaMap by vm.roomMetaMap.collectAsState()
    val callLogs by vm.callLogs.collectAsState()
    val starredMessages by vm.starredMessages.collectAsState()
    val driveState by vm.driveState.collectAsState()
    val wp = LocalWpColors.current
    val pagerTabs = HomeTab.entries
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { pagerTabs.size })
    val pagerScope = rememberCoroutineScope()
    val selectedTab = pagerTabs[pagerState.currentPage.coerceIn(0, pagerTabs.lastIndex)]
    var showStarredSheet by remember { mutableStateOf(false) }
    var showDriveSheet by remember { mutableStateOf(false) }
    var chatsSearchExpanded by remember { mutableStateOf(false) }
    var chatsSearchQuery by remember { mutableStateOf("") }
    val appLockSupported = remember(context) { AppLockManager.canAuthenticate(context) }
    val totalUnread = remember(roomMetaMap) { roomMetaMap.values.sumOf { it.unreadCount } }
    val missedCallsCount = remember(callLogs) { callLogs.count { it.direction == CallDirection.MISSED } }
    val onlineFriendsCount = remember(savedFriends, nowMs) {
        savedFriends.count { f ->
            val d = nowMs - f.friendActiveAtMs
            f.friendActiveAtMs > 0L && d in -30_000L until HOME_LIVE_TTL_MS
        }
    }

    val hasActiveMedia = activeRoom != null && (
        currentVideoId.isNotBlank() ||
            videoQueue.isNotEmpty() ||
            activeController?.voiceManager?.voiceEnabled == true
        )
    BackHandler(enabled = hasActiveMedia) {
        activity?.moveTaskToBack(true)
    }
    BackHandler(enabled = !hasActiveMedia && pagerState.currentPage != 0) {
        pagerScope.launch { pagerState.animateScrollToPage(0) }
    }
    BackHandler(
        enabled = selectedTab == HomeTab.CHATS && (chatsSearchExpanded || chatsSearchQuery.isNotBlank()),
    ) {
        chatsSearchQuery = ""
        chatsSearchExpanded = false
    }

    var keepAliveStatus by remember { mutableStateOf(BackgroundKeepAlive.readStatus(context)) }
    var usageAccessGranted by remember { mutableStateOf(DeviceInstallTracker.hasUsageAccessPermission(context)) }
    var notifAccessGranted by remember {
        mutableStateOf(com.watchparty.app.core.keepalive.LiveAppMonitorService.isAccessGranted(context))
    }
    val presenceActive by com.watchparty.app.core.keepalive.PresenceService.runningFlow.collectAsState()

    // Check for app updates on launch and whenever Google Sign-In state resolves.
    LaunchedEffect(googleAccount.signedIn, googleAccount.uid) {
        if (!googleAccount.signedIn) {
            chatsSearchExpanded = false
            chatsSearchQuery = ""
        }
        vm.checkForUpdates(manual = false)
    }

    // Refresh "Install unknown apps" and background keep-alive status when returning from Settings.
    DisposableEffect(lifecycleOwner, context) {
        val lifecycle = lifecycleOwner?.lifecycle
        if (lifecycle == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    vm.refreshInstallPermissionState(context)
                    vm.checkForUpdatesIfStale()
                    keepAliveStatus = BackgroundKeepAlive.readStatus(context)
                    val nowUsageGranted = DeviceInstallTracker.hasUsageAccessPermission(context)
                    val nowNotifGranted = com.watchparty.app.core.keepalive.LiveAppMonitorService.isAccessGranted(context)
                    if (nowUsageGranted != usageAccessGranted || nowNotifGranted != notifAccessGranted) {
                        usageAccessGranted = nowUsageGranted
                        notifAccessGranted = nowNotifGranted
                        vm.forcePresenceHeartbeatNow()
                    }
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
    }

    // Lightweight local 15s tick so "In room now" badges expire automatically with zero Firestore reads.
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            nowMs = ServerClock.nowMs()
        }
    }

    LaunchedEffect(settingsLoaded, googleAccount.signedIn, googleAccount.displayName) {
        if (settingsLoaded && name.isBlank() && googleAccount.displayName.isNotBlank()) {
            name = googleAccount.displayName.take(24)
            vm.updateDisplayName(name)
        }
    }

    SystemBars(light = !wp.isDark, color = wp.bg)
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    Box(modifier = Modifier.fillMaxSize()) {
        IosGlassBackdrop(dark = wp.isDark)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.ime),
        ) {
        val isAdminUser = updateState.isAdmin || adminControlState.isAdmin
        val showChatsSearchAction = selectedTab == HomeTab.CHATS && googleAccount.configured && googleAccount.signedIn
        HomeHeader(
            selectedTab = selectedTab,
            onlineFriendsCount = onlineFriendsCount,
            versionLabel = "v${updateState.currentVersionName} (Build ${updateState.currentVersionCode})",
            showSearchAction = showChatsSearchAction,
            searchActive = chatsSearchExpanded || chatsSearchQuery.isNotBlank(),
            onSearchClick = {
                if (chatsSearchExpanded || chatsSearchQuery.isNotBlank()) {
                    chatsSearchQuery = ""
                    chatsSearchExpanded = false
                } else {
                    chatsSearchExpanded = true
                }
            },
            updateAvailable = updateState.updateAvailable,
            checkingUpdate = updateState.checking,
            onUpdateIconClick = {
                if (updateState.updateAvailable || isAdminUser) {
                    vm.clearUpdateMessages()
                    showUpdateDialog = true
                } else {
                    vm.checkForUpdates(manual = true) { available, msg ->
                        if (available) {
                            showUpdateDialog = true
                        } else {
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
        )

        if (activeRoom != null && activeController != null && selectedTab != HomeTab.SETTINGS) {
            HomeMiniPlayerBar(
                roomTitle = activeRoom.title,
                currentVideoId = currentVideoId,
                songTitle = videoTitles[currentVideoId],
                controller = activeController,
                onOpenRoom = { vm.reopenRoom() },
                onCloseRoom = { vm.leaveRoom() },
            )
            Spacer(Modifier.height(8.dp))
        }

        val remoteBroadcast = adminControlState.remoteSettings
        val effectiveBroadcastId = remoteBroadcast.broadcastId.ifBlank {
            "default:${remoteBroadcast.broadcastTitle.hashCode()}:${remoteBroadcast.broadcastMessage.hashCode()}"
        }
        val showBroadcast = remoteBroadcast.broadcastEnabled &&
            remoteBroadcast.broadcastMessage.isNotBlank() &&
            dismissedBroadcastId != effectiveBroadcastId
        AnimatedVisibility(
            visible = showBroadcast && selectedTab != HomeTab.SETTINGS,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column {
                HomeBroadcastBanner(
                    title = remoteBroadcast.broadcastTitle.ifBlank { "Announcement" },
                    message = remoteBroadcast.broadcastMessage,
                    onDismiss = {
                        vm.dismissBroadcast(effectiveBroadcastId)
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        AnimatedVisibility(
            visible = updateState.updateAvailable && updateState.latestRelease != null && selectedTab != HomeTab.SETTINGS,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val rel = updateState.latestRelease
            if (rel != null) {
                Column {
                    HomeUpdateBanner(
                        release = rel,
                        state = updateState,
                        onClick = {
                            vm.clearUpdateMessages()
                            showUpdateDialog = true
                        },
                        onInstallReady = {
                            vm.installDownloadedUpdate(context)
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { page ->
            when (pagerTabs[page]) {
                HomeTab.CHATS -> {
                    if (googleAccount.configured && googleAccount.signedIn) {
                        HomeChatsTab(
                            account = googleAccount,
                            friends = savedFriends,
                            groups = groupRooms,
                            roomMetaMap = roomMetaMap,
                            starredCount = starredMessages.size,
                            nowMs = nowMs,
                            searchExpanded = chatsSearchExpanded,
                            searchQuery = chatsSearchQuery,
                            onSearchQueryChange = { chatsSearchQuery = it.take(80) },
                            onCloseSearch = {
                                chatsSearchQuery = ""
                                chatsSearchExpanded = false
                            },
                            onJoinFriend = { friend -> vm.joinGoogleFriendRoom(friend, name) },
                            onJoinGroup = { group -> vm.joinGroupRoom(group, name) },
                            onCreateGroup = { title, emails, onDone -> vm.createGroupRoom(title, emails, onDone) },
                            onDeleteGroup = { code -> vm.deleteGroupRoom(code) },
                            onRemoveFriend = { friendId -> vm.removeGoogleFriend(friendId) },
                            onTogglePinRoom = { code, pinned, title, email ->
                                vm.togglePinRoom(code, pinned, title, email)
                            },
                            onToggleMuteRoom = { code, muted, title, email ->
                                vm.toggleMuteRoom(code, muted, title, email)
                            },
                            onJoinSelfRoom = { vm.joinGoogleSelfRoom(name) },
                            onAddFriend = { email, onDone -> vm.addGoogleFriend(email, onDone = onDone) },
                            onOpenStarred = { showStarredSheet = true },
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .navigationBarsPadding()
                                .padding(bottom = 112.dp),
                        ) {
                            HomeHeroCard()
                            Spacer(Modifier.height(14.dp))
                            if (googleAccount.configured) {
                                GoogleSyncCard(
                                    account = googleAccount,
                                    friends = savedFriends,
                                    nowMs = nowMs,
                                    displayName = name,
                                    onNameChange = {
                                        val clean = it.take(24)
                                        name = clean
                                        vm.updateDisplayName(clean)
                                    },
                                    onSignIn = { act ->
                                        vm.signInWithGoogle(act) { googleName ->
                                            if (name.isBlank()) {
                                                name = googleName
                                                vm.updateDisplayName(googleName)
                                            }
                                        }
                                    },
                                    onSignOut = { act -> vm.signOutGoogle(act) },
                                    onClearError = { vm.clearGoogleError() },
                                    onJoinSelfRoom = { vm.joinGoogleSelfRoom(name) },
                                    onAddFriend = { email, onDone -> vm.addGoogleFriend(email, onDone = onDone) },
                                    onJoinFriend = { friend -> vm.joinGoogleFriendRoom(friend, name) },
                                    onRemoveFriend = { friendId -> vm.removeGoogleFriend(friendId) },
                                )
                            } else {
                                SectionCard(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    dark = wp.isDark,
                                    padding = 16.dp,
                                ) {
                                    SectionLabel("Google sync", dark = wp.isDark)
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = googleAccount.error ?: "Unable to load Google Sync. Please reopen the app.",
                                        color = if (wp.isDark) Color(0xFFFF7A8A) else Wa.Red,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                    )
                                }
                            }
                        }
                    }
                }

                HomeTab.WATCH -> {
                    HomeWatchTab(
                        friends = savedFriends,
                        nowMs = nowMs,
                        driveConnected = driveState.connected,
                        driveAccountEmail = driveState.accountEmail,
                        onOpenGoogleDrive = { showDriveSheet = true },
                        onJoinSelfRoom = { vm.joinGoogleSelfRoom(name) },
                        onJoinFriend = { friend -> vm.joinGoogleFriendRoom(friend, name) },
                        onQuickPlayLink = { raw ->
                            val yt = parseYoutubeMessageLink(raw)
                            val sp = if (yt == null) SpotifyResolver.parseSpotifyLink(raw) else null
                            val gd = if (yt == null && sp == null) GoogleDriveManager.parseDriveLink(raw) else null
                            if (!googleAccount.signedIn) {
                                Toast.makeText(context, "Sign in with Google on Chats tab first", Toast.LENGTH_SHORT).show()
                                pagerScope.launch { pagerState.animateScrollToPage(0) }
                            } else if (yt == null && sp == null && gd == null) {
                                Toast.makeText(context, "Paste a valid YouTube, Spotify, or Drive link", Toast.LENGTH_SHORT).show()
                            } else if (gd != null && !driveState.connected) {
                                Toast.makeText(context, "Connect Google Drive to stream Drive files", Toast.LENGTH_SHORT).show()
                                showDriveSheet = true
                            } else {
                                vm.joinGoogleSelfRoom(name)
                                if (yt != null) {
                                    if (yt.playlistId != null) {
                                        vm.loadPlaylist(yt.playlistId, yt.videoId) { }
                                    } else if (yt.videoId != null) {
                                        vm.markYoutubeVideo(yt.videoId)
                                        vm.loadVideo(yt.videoId)
                                    }
                                } else if (sp != null) {
                                    vm.loadSpotifyLink(sp) { }
                                } else if (gd != null) {
                                    vm.playDriveLinkId(gd.fileId)
                                }
                            }
                        },
                    )
                }

                HomeTab.CALLS -> {
                    HomeCallsTab(
                        callLogs = callLogs,
                        friends = savedFriends,
                        nowMs = nowMs,
                        onCallBack = { log ->
                            val match = savedFriends.firstOrNull { it.roomCode == log.roomCode }
                            val groupMatch = if (match == null) {
                                groupRooms.firstOrNull { it.roomCode == log.roomCode }
                            } else {
                                null
                            }
                            if (match != null) {
                                vm.joinGoogleFriendRoom(match, name)
                            } else if (groupMatch != null) {
                                vm.joinGroupRoom(groupMatch, name)
                            } else if (googleAccount.signedIn && log.peerEmail.isNotBlank()) {
                                vm.joinRoom(
                                    code = log.roomCode,
                                    name = name.ifBlank { googleAccount.displayName.ifBlank { "Guest" } },
                                    memberEmails = listOf(googleAccount.email, log.peerEmail).sorted(),
                                    title = log.peerName,
                                )
                            } else {
                                Toast.makeText(context, "Add this friend to call again", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onCallFriend = { friend -> vm.joinGoogleFriendRoom(friend, name) },
                        onClearLogs = { vm.clearCallLogs() },
                    )
                }

                HomeTab.SETTINGS -> {
                    HomeSettingsTab(
                        account = googleAccount,
                        displayName = name,
                        themeMode = themeMode,
                        wallpaperId = chatWallpaperId,
                        appLockEnabled = appLockEnabled,
                        appLockTimeoutSec = appLockTimeoutSec,
                        appLockSupported = appLockSupported,
                        readReceiptsEnabled = readReceiptsEnabled,
                        typingIndicatorsEnabled = typingIndicatorsEnabled,
                        shareCallStatusEnabled = shareCallStatusEnabled,
                        usageAccessGranted = usageAccessGranted,
                        notifAccessGranted = notifAccessGranted,
                        inviteRingtoneEnabled = inviteRingtoneEnabled,
                        appLanguage = appLanguage,
                        fcmStatus = fcmStatus,
                        outboxPendingCount = outboxPendingCount,
                        starredCount = starredMessages.size,
                        keepAliveStatus = keepAliveStatus,
                        presenceActive = presenceActive,
                        driveConnected = driveState.connected,
                        driveAccountEmail = driveState.accountEmail,
                        isAdmin = isAdminUser,
                        versionLabel = "v${updateState.currentVersionName} (${updateState.currentVersionCode})",
                        onEditName = { clean ->
                            name = clean
                            vm.updateDisplayName(clean)
                        },
                        onSignOut = { activity?.let { vm.signOutGoogle(it) } },
                        onOpenGoogleDrive = { showDriveSheet = true },
                        onSelectThemeMode = { vm.setThemeMode(it) },
                        onSelectLanguage = { tag ->
                            vm.setAppLanguage(tag)
                            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                                activity?.recreate()
                            }
                        },
                        onSelectWallpaper = { vm.setChatWallpaperId(it) },
                        onToggleAppLock = { vm.setAppLockEnabled(it) },
                        onSelectLockTimeout = { vm.setAppLockTimeoutSec(it) },
                        onToggleReadReceipts = { vm.setReadReceiptsEnabled(it) },
                        onToggleTypingIndicators = { vm.setTypingIndicatorsEnabled(it) },
                        onToggleShareCallStatus = { enabled ->
                            vm.setShareCallStatusEnabled(enabled)
                            vm.forcePresenceHeartbeatNow()
                        },
                        onOpenUsageAccess = { DeviceInstallTracker.openUsageAccessSettings(context) },
                        onOpenNotifAccess = {
                            com.watchparty.app.core.keepalive.LiveAppMonitorService.openSettings(context)
                        },
                        onToggleInviteRingtone = { vm.setInviteRingtoneEnabled(it) },
                        onFlushOutbox = {
                            vm.flushOfflineQueue()
                            Toast.makeText(context, "Syncing offline queue…", Toast.LENGTH_SHORT).show()
                        },
                        onRetryFcm = {
                            vm.refreshFcmToken()
                            Toast.makeText(context, "Refreshing FCM status…", Toast.LENGTH_SHORT).show()
                        },
                        onOpenStarred = { showStarredSheet = true },
                        onEnableBatteryUnrestricted = { BackgroundKeepAlive.requestIgnoreBatteryOptimizations(context) },
                        onEnableNotifications = { BackgroundKeepAlive.openNotificationSettings(context) },
                        onOpenExactAlarms = { BackgroundKeepAlive.openExactAlarmSettings(context) },
                        onStartKeepAliveService = {
                            com.watchparty.app.core.keepalive.KeepAliveJobService.schedule(context)
                            com.watchparty.app.core.keepalive.KeepAliveAlarm.schedule(context)
                            com.watchparty.app.core.keepalive.PresenceService.start(context)
                            Toast.makeText(
                                context,
                                if (presenceActive) "Keep-Alive Service active" else "Starting Keep-Alive Service…",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        onOpenAutostart = { BackgroundKeepAlive.openOemAutostartOrAppSettings(context) },
                        onOpenOemBattery = { BackgroundKeepAlive.openOemBatterySaver(context) },
                        onCheckUpdates = {
                            vm.checkForUpdates(manual = true) { available, msg ->
                                if (available) showUpdateDialog = true
                                else Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onOpenAdmin = { vm.openAdminDashboard() },
                    )
                }
            }
        }
        }

        AnimatedVisibility(
            visible = !imeVisible,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            WpBottomNavBar(
                selectedTab = selectedTab,
                totalUnread = totalUnread,
                missedCallsCount = missedCallsCount,
                onSelect = { tab ->
                    val target = pagerTabs.indexOf(tab)
                    if (target >= 0 && target != pagerState.currentPage) {
                        pagerScope.launch { pagerState.animateScrollToPage(target) }
                    }
                },
                modifier = Modifier.navigationBarsPadding(),
            )
        }
    }

    if (showStarredSheet) {
        GlobalStarredSheet(
            starred = starredMessages,
            onDismiss = { showStarredSheet = false },
        )
    }

    if (showUpdateDialog) {
        val isAdminUser = updateState.isAdmin || adminControlState.isAdmin
        AppUpdateDialog(
            state = if (updateState.isAdmin == isAdminUser) updateState else updateState.copy(isAdmin = isAdminUser),
            devicesState = installedDevicesState,
            onDismiss = { showUpdateDialog = false },
            onCheckNow = {
                vm.checkForUpdates(manual = true) { _, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            onRefreshDevices = { vm.loadInstalledDevices() },
            onRemoveDevice = { installId -> vm.removeInstalledDevice(installId) },
            onOpenFullAdmin = {
                showUpdateDialog = false
                vm.openAdminDashboard()
            },
            onDownloadAndInstall = { rel ->
                vm.startAppUpdateDownload(context, rel)
            },
            onInstallReady = {
                vm.installDownloadedUpdate(context)
            },
            onCancelDownload = {
                vm.cancelAppUpdateDownload()
            },
            onOpenBrowser = { rel ->
                vm.openUpdateInBrowser(context, rel)
            },
            onPublishUpdate = { code, verName, apkUrl, pageUrl, notes, onDone ->
                vm.publishAppUpdate(code, verName, apkUrl, pageUrl, notes, onDone)
            },
        )
    }

    if (showDriveSheet) {
        GoogleDriveSheet(
            state = driveState,
            firebaseSignedIn = googleAccount.signedIn,
            inRoom = activeRoom != null,
            accentColor = wp.accent,
            onConnectDrive = {
                val act = activity
                if (act != null) {
                    vm.connectGoogleDrive(act)
                } else {
                    Toast.makeText(context, "Unable to open Google sign-in right now", Toast.LENGTH_SHORT).show()
                }
            },
            onDisconnectDrive = { vm.disconnectGoogleDrive() },
            onRefresh = { vm.refreshDriveFiles() },
            onOpenFolder = { folder -> vm.openDriveFolder(folder) },
            onNavigateBreadcrumb = { idx -> vm.navigateDriveBreadcrumb(idx) },
            onSearchQueryChange = { q -> vm.setDriveSearchQuery(q) },
            onSearchSubmit = { q -> vm.searchDriveFiles(q) },
            onSelectFilter = { filter -> vm.setDriveFilter(filter) },
            onPlayFile = { file ->
                if (!googleAccount.signedIn) {
                    Toast.makeText(context, "Please complete sign-in first", Toast.LENGTH_SHORT).show()
                } else {
                    if (activeRoom == null) {
                        vm.joinGoogleSelfRoom(name)
                    }
                    val vid = vm.playDriveFile(file)
                    activeController?.startLocalPlayback(vid)
                }
            },
            onQueueFile = { file ->
                if (activeRoom == null) {
                    vm.joinGoogleSelfRoom(name)
                }
                val res = vm.queueDriveFile(file)
                val msg = when (res) {
                    MainViewModel.QueueAddResult.ADDED -> "Added ${file.name} to queue"
                    MainViewModel.QueueAddResult.ALREADY_IN_QUEUE -> "Already in queue"
                    MainViewModel.QueueAddResult.QUEUE_FULL -> "Queue is full"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            onCreateFolder = { folderName, onDone -> vm.createDriveFolder(folderName, onDone) },
            onRenameFile = { file, newName, onDone -> vm.renameDriveFile(file, newName, onDone) },
            onShareFilePublic = { file, onDone -> vm.shareDriveFilePublic(file, onDone) },
            onShareFileToChat = { file, makePublic, onDone -> vm.shareDriveFileToChat(file, makePublic, onDone) },
            onBackupRoom = { onDone -> vm.backupActiveRoomToDrive(onDone) },
            onTrashFile = { file, onDone -> vm.trashDriveFile(file, onDone) },
            onDeleteFile = { file, onDone -> vm.deleteDriveFile(file, onDone) },
            onDismiss = {
                vm.clearDriveNotices()
                showDriveSheet = false
            },
        )
    }
}

@Composable
private fun HomeMiniPlayerBar(
    roomTitle: String,
    currentVideoId: String,
    songTitle: String?,
    controller: RoomPlaybackController,
    onOpenRoom: () -> Unit,
    onCloseRoom: () -> Unit,
) {
    val paused = controller.paused
    val pos = controller.progress.position
    val dur = controller.progress.duration
    val unread = controller.unreadChatCount
    val headline = when {
        !songTitle.isNullOrBlank() -> "$songTitle · Live Sync"
        currentVideoId.isNotBlank() -> "$roomTitle · Live Sync"
        else -> "$roomTitle · Room active"
    }
    val voiceEnabled = controller.voiceManager.voiceEnabled
    val voiceDotColor = if (voiceEnabled) {
        val vmVoice = controller.voiceManager
        when {
            vmVoice.selfMuted -> Wa.Red
            vmVoice.voiceStatus == VoiceStatus.CONNECTED -> Wa.Green
            else -> Wa.Amber
        }
    } else {
        null
    }
    val subline = when {
        controller.crossfadeActive -> buildString {
            append("Crossfading Deck B")
            if (unread > 0) append(" · $unread new") else append(" · Tap Room")
        }
        controller.manualDeckBReady -> buildString {
            append("Deck B ready (45s RAM)")
            if (dur > 0.0) {
                append(" · ")
                append(fmtDuration(pos))
                append("/")
                append(fmtDuration(dur))
            }
            if (unread > 0) append(" · $unread new") else if (dur <= 0.0) append(" · Tap Room")
        }
        else -> buildString {
            val showingRoomInHeadline = songTitle.isNullOrBlank()
            if (!showingRoomInHeadline) {
                append(roomTitle)
                if (dur > 0.0 || unread > 0) append(" · ")
            }
            if (dur > 0.0) {
                append(fmtDuration(pos))
                append(" / ")
                append(fmtDuration(dur))
            } else if (showingRoomInHeadline && unread == 0) {
                append("Tap Room")
            }
            if (unread > 0) {
                if (dur > 0.0) append(" · ")
                append("$unread new")
            } else if (!showingRoomInHeadline && dur > 0.0) {
                append(" · Tap Room")
            }
        }
    }

    val wp = LocalWpColors.current
    val actionInk = if (wp.isDark) Wa.Sky else wp.accent
    val actionFill = if (wp.isDark) Color(0x290A84FF) else Color(0x1F007AFF)
    val actionBorder = if (wp.isDark) Color(0x5C0A84FF) else Color(0x52007AFF)
    val closeFill = if (wp.isDark) Color(0x1AFFFFFF) else Color(0x140F172A)
    val rawProgress = if (dur > 0.0) (pos / dur).toFloat().coerceIn(0f, 1f) else 0f
    val progressFraction by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = tween(durationMillis = 320),
        label = "miniPlayerProgress",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 2.dp)
            .hyperClickable(pressedScale = 0.985f, onClick = onOpenRoom)
            .iosGlassSurface(
                shape = RoundedCornerShape(22.dp),
                dark = wp.isDark,
                accentBorder = if (controller.crossfadeActive) wp.accent.copy(alpha = 0.6f) else null,
                strong = false,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Brush.linearGradient(listOf(Wa.Accent, Wa.AccentDeep)))
                    .border(0.75.dp, Color(0x47FFFFFF), RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (currentVideoId.isNotBlank()) {
                    AnimatedEqualizerBars(
                        playing = !paused,
                        color = Color.White,
                        barCount = 3,
                        maxHeight = 13.dp,
                        barWidth = 2.6.dp,
                        barSpacing = 2.2.dp,
                        crossfading = controller.crossfadeActive,
                    )
                } else {
                    StatusDot(online = !paused, size = 9.dp, color = Color.White)
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headline,
                    color = wp.ink,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (voiceDotColor != null) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(voiceDotColor),
                        )
                    }
                    Text(
                        text = subline,
                        color = if (unread > 0) actionInk else wp.muted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
            if (currentVideoId.isNotBlank()) {
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 42.dp, minHeight = 42.dp)
                        .clip(CircleShape)
                        .clickable { controller.togglePlay() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(actionFill)
                            .border(1.dp, actionBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedPlayPauseIcon(
                            paused = paused,
                            tint = actionInk,
                            playIconSize = 18.dp,
                            pauseBarWidth = 2.8.dp,
                            pauseBarHeight = 11.dp,
                            pauseBarGap = 2.8.dp,
                        )
                    }
                }
            }
            Spacer(Modifier.width(2.dp))
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onCloseRoom),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(closeFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Leave room",
                        tint = wp.muted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        if (dur > 0.0) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(wp.line.copy(alpha = 0.55f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .height(2.dp)
                        .background(Wa.Accent),
                )
            }
        }
    }
}

@Composable
private fun HomeHeader(
    selectedTab: HomeTab,
    onlineFriendsCount: Int,
    versionLabel: String,
    showSearchAction: Boolean,
    searchActive: Boolean,
    onSearchClick: () -> Unit,
    updateAvailable: Boolean,
    checkingUpdate: Boolean,
    onUpdateIconClick: () -> Unit,
) {
    val wp = LocalWpColors.current
    val chatsSub = when (onlineFriendsCount) {
        0 -> stringResource(R.string.header_sub_chats_ready)
        1 -> stringResource(R.string.header_sub_chats_online_one)
        else -> stringResource(R.string.header_sub_chats_online_many, onlineFriendsCount)
    }
    val (headerTitle, headerSubtitle) = when (selectedTab) {
        HomeTab.CHATS -> stringResource(R.string.app_name) to chatsSub
        HomeTab.WATCH -> stringResource(R.string.nav_watch) to stringResource(R.string.header_sub_watch)
        HomeTab.CALLS -> stringResource(R.string.nav_calls) to stringResource(R.string.header_sub_calls)
        HomeTab.SETTINGS -> stringResource(R.string.nav_settings) to "Watch Party $versionLabel"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = headerTitle,
                color = wp.ink,
                fontSize = 25.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = headerSubtitle,
                color = wp.muted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TabularNumStyle,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showSearchAction) {
                IosGlassCircleIcon(
                    icon = if (searchActive) Icons.Filled.Close else Icons.Filled.Search,
                    contentDescription = if (searchActive) "Close search" else "Search chats",
                    onClick = onSearchClick,
                    dark = wp.isDark,
                    tint = if (searchActive) (if (wp.isDark) Wa.Sky else wp.accent) else wp.ink,
                    size = 38.dp,
                    iconSize = 18.dp,
                    accentBorder = if (searchActive) wp.accent else null,
                )
            }
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .hyperClickable(pressedScale = 0.92f, onClick = onUpdateIconClick),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .iosGlassSurface(
                            shape = CircleShape,
                            dark = wp.isDark,
                            accentBorder = if (updateAvailable) wp.accent else null,
                            strong = false,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checkingUpdate) {
                        CircularProgressIndicator(
                            color = wp.accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Icon(
                            Icons.Filled.Notifications,
                            contentDescription = "App updates",
                            tint = if (updateAvailable) (if (wp.isDark) Wa.Sky else wp.accent) else wp.ink,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (updateAvailable) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 1.dp, y = (-1).dp)
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(wp.accent)
                            .border(1.5.dp, wp.bg, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "1",
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeUpdateBanner(
    release: AppReleaseInfo,
    state: AppUpdateState,
    onClick: () -> Unit,
    onInstallReady: () -> Unit,
) {
    val wp = LocalWpColors.current
    val pct = if (state.downloading && state.downloadProgress >= 0f) {
        (state.downloadProgress * 100f).toInt().coerceIn(0, 100)
    } else {
        -1
    }
    val isReady = !state.downloading && state.downloadedApkPath != null
    val title = when {
        state.downloading -> "Downloading v${release.versionName}…"
        isReady -> "Update v${release.versionName} ready"
        else -> "Watch Party update available"
    }
    val subtitle = when {
        state.downloading && pct >= 0 -> "Auto-downloading update… $pct%"
        state.downloading -> "Auto-downloading update…"
        isReady -> "Auto-downloaded · Tap Install now"
        else -> "New version v${release.versionName} available"
    }

    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .hyperClickable(pressedScale = 0.98f, onClick = onClick)
            .iosGlassSurface(
                shape = RoundedCornerShape(22.dp),
                dark = wp.isDark,
                accentBorder = wp.accent,
                strong = true,
            )
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(wp.accentSoft)
                    .border(1.dp, wp.accent.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (state.downloading) {
                    CircularProgressIndicator(
                        color = wp.accent,
                        strokeWidth = 2.4.dp,
                        modifier = Modifier.size(22.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = wp.accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = wp.ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = wp.muted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            if (isReady) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(wp.accent)
                        .hyperClickable(pressedScale = 0.94f, onClick = onInstallReady)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Install",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open update",
                    tint = wp.muted,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        if (state.downloading) {
            Spacer(Modifier.height(10.dp))
            if (state.downloadProgress >= 0f) {
                LinearProgressIndicator(
                    progress = { state.downloadProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = wp.accent,
                    trackColor = wp.line,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = wp.accent,
                    trackColor = wp.line,
                )
            }
        }
    }
}

private fun formatMb(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))

private fun formatRelativeSeen(lastSeenMs: Long, nowMs: Long): String {
    if (lastSeenMs <= 0L) return "Unknown"
    val diffSec = ((nowMs - lastSeenMs).coerceAtLeast(0L)) / 1000L
    return when {
        diffSec < 90L -> "Just now"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}

@Composable
private fun HomeBroadcastBanner(
    title: String,
    message: String,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .iosGlassSurface(shape = shape, dark = wp.isDark, accentBorder = wp.accent, strong = false)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .size(8.dp)
                .clip(CircleShape)
                .background(wp.accent),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = wp.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = message,
                color = wp.ink,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
                .clip(CircleShape)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Dismiss announcement",
                tint = wp.muted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun AppUpdateDialog(
    state: AppUpdateState,
    devicesState: InstalledDevicesState,
    onDismiss: () -> Unit,
    onCheckNow: () -> Unit,
    onRefreshDevices: () -> Unit,
    onRemoveDevice: (String) -> Unit,
    onOpenFullAdmin: () -> Unit,
    onDownloadAndInstall: (AppReleaseInfo) -> Unit,
    onInstallReady: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenBrowser: (AppReleaseInfo) -> Unit,
    onPublishUpdate: (Int, String, String, String, String, (String?) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val release = state.latestRelease
    var showDevicesPanel by remember { mutableStateOf(false) }
    var showAdminForm by remember { mutableStateOf(false) }
    LaunchedEffect(state.isAdmin) {
        if (state.isAdmin && devicesState.lastLoadedAtMs == 0L && !devicesState.loading) {
            onRefreshDevices()
        }
    }
    var draftBuild by remember(release, state.currentVersionCode) {
        mutableStateOf((maxOf(release?.versionCode ?: 0, state.currentVersionCode)).toString())
    }
    var draftVer by remember(release, state.currentVersionName) {
        mutableStateOf(release?.versionName?.ifBlank { state.currentVersionName } ?: state.currentVersionName)
    }
    var draftApkUrl by remember(release, state.defaultApkUrl) {
        mutableStateOf(release?.apkUrl?.ifBlank { state.defaultApkUrl } ?: state.defaultApkUrl)
    }
    var draftPageUrl by remember(release, state.defaultDownloadPageUrl) {
        mutableStateOf(release?.downloadPageUrl?.ifBlank { state.defaultDownloadPageUrl } ?: state.defaultDownloadPageUrl)
    }
    var draftNotes by remember(release, state.defaultReleaseNotes) {
        mutableStateOf(release?.releaseNotes?.ifBlank { state.defaultReleaseNotes } ?: state.defaultReleaseNotes)
    }

    val wp = LocalWpColors.current
    val greenInk = if (wp.isDark) Wa.Green else Wa.GreenDark
    val errorInk = if (wp.isDark) Color(0xFFFF7A8A) else Wa.Red

    AlertDialog(
        onDismissRequest = { if (!state.downloading) onDismiss() },
        shape = RoundedCornerShape(28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        titleContentColor = wp.ink,
        textContentColor = wp.ink,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(wp.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = wp.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (state.updateAvailable) "Watch Party update" else "App version",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = wp.ink,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(wp.cardElevated)
                        .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Installed: v${state.currentVersionName} (Build ${state.currentVersionCode})",
                        color = wp.muted,
                        fontSize = 12.sp,
                    )
                    if (release != null) {
                        val sizePart = if (release.apkSizeBytes > 0L) " · ${formatMb(release.apkSizeBytes)}" else ""
                        Text(
                            text = "Latest: v${release.versionName} (Build ${release.versionCode})$sizePart",
                            color = if (state.updateAvailable) wp.accent else wp.ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    } else {
                        Text(
                            text = "You're on the latest version",
                            color = greenInk,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                if (release != null && release.releaseNotes.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(wp.field)
                            .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                    ) {
                        Text(
                            text = "What's new",
                            color = wp.muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = release.releaseNotes,
                            color = wp.ink,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                        )
                    }
                }

                if (state.downloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (state.downloadProgress >= 0f) {
                            LinearProgressIndicator(
                                progress = { state.downloadProgress.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape),
                                color = wp.accent,
                                trackColor = wp.cardElevated,
                            )
                            val pct = (state.downloadProgress * 100f).toInt().coerceIn(0, 100)
                            Text(
                                text = "${formatMb(state.downloadedBytes)} / ${formatMb(state.totalBytes)} ($pct%)",
                                color = wp.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape),
                                color = wp.accent,
                                trackColor = wp.cardElevated,
                            )
                            Text(
                                text = if (state.downloadedBytes > 0L) {
                                    "Downloading… ${formatMb(state.downloadedBytes)}"
                                } else {
                                    "Downloading APK…"
                                },
                                color = wp.accent,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                val statusMsg = state.statusMessage
                if (!statusMsg.isNullOrBlank()) {
                    Text(
                        text = statusMsg,
                        color = greenInk,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }

                val errMsg = state.error
                if (!errMsg.isNullOrBlank()) {
                    Text(
                        text = errMsg,
                        color = errorInk,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }

                if (state.updateAvailable && release != null) {
                    when {
                        state.downloading -> {
                            TextButton(
                                onClick = onCancelDownload,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Cancel download", color = errorInk, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        state.downloadedApkPath != null -> {
                            GradientButton(
                                text = "Install v${release.versionName} now",
                                enabled = true,
                                onClick = onInstallReady,
                                modifier = Modifier.fillMaxWidth(),
                                height = 44.dp,
                            )
                        }
                        else -> {
                            GradientButton(
                                text = "Download & Install",
                                enabled = true,
                                onClick = { onDownloadAndInstall(release) },
                                modifier = Modifier.fillMaxWidth(),
                                height = 44.dp,
                            )
                        }
                    }

                    if (!state.downloading) {
                        TextButton(
                            onClick = { onOpenBrowser(release) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Open download in Browser",
                                color = wp.accent,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                } else {
                    GradientButton(
                        text = if (state.checking) "Checking…" else "Check for updates",
                        enabled = !state.checking,
                        onClick = onCheckNow,
                        modifier = Modifier.fillMaxWidth(),
                        height = 42.dp,
                    )
                }

                if (state.isAdmin) {
                    HorizontalDivider(color = wp.line)
                    GradientButton(
                        text = "Open Full Admin Dashboard",
                        enabled = true,
                        onClick = onOpenFullAdmin,
                        modifier = Modifier.fillMaxWidth(),
                        height = 40.dp,
                    )
                    HorizontalDivider(color = wp.line)

                    // ---- Admin Installed Devices Tracker ----
                    val nowTs = remember(devicesState.lastLoadedAtMs, devicesState.devices) {
                        ServerClock.nowMs()
                    }
                    val totalDevices = devicesState.devices.size
                    val onlineCount = devicesState.devices.count {
                        it.lastSeenMs > 0L && (nowTs - it.lastSeenMs) <= DeviceInstallTracker.ONLINE_WINDOW_MS
                    }
                    val active24h = devicesState.devices.count {
                        it.lastSeenMs > 0L && (nowTs - it.lastSeenMs) <= 86_400_000L
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                showDevicesPanel = !showDevicesPanel
                                if (showDevicesPanel && devicesState.lastLoadedAtMs == 0L && !devicesState.loading) {
                                    onRefreshDevices()
                                }
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Installed Devices (Admin)",
                                color = wp.ink,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            val capTag = if (totalDevices >= DeviceInstallTracker.MAX_ADMIN_LIST_LIMIT.toInt()) {
                                " (latest 100)"
                            } else {
                                ""
                            }
                            Text(
                                text = if (devicesState.loading && devicesState.lastLoadedAtMs == 0L) {
                                    "Counting installed phones…"
                                } else {
                                    "Online: $onlineCount · Active 24h: $active24h · Total: $totalDevices$capTag"
                                },
                                color = wp.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = if (showDevicesPanel) "Hide" else "View",
                            color = wp.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    AnimatedVisibility(
                        visible = showDevicesPanel,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(wp.cardElevated)
                                .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "$totalDevices device(s) registered",
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                )
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = !devicesState.loading) { onRefreshDevices() }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (devicesState.loading) {
                                        CircularProgressIndicator(
                                            color = greenInk,
                                            strokeWidth = 1.8.dp,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Spacer(Modifier.width(5.dp))
                                    }
                                    Text(
                                        text = if (devicesState.loading) "Refreshing…" else "Refresh",
                                        color = greenInk,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }

                            devicesState.error?.let { err ->
                                Text(
                                    text = err,
                                    color = errorInk,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                )
                            }

                            if (!devicesState.loading && devicesState.devices.isEmpty() && devicesState.error == null) {
                                Text(
                                    text = "No devices registered yet. Devices appear here once users open the app.",
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                )
                            } else {
                                devicesState.devices.forEach { dev ->
                                    val isOnline = dev.lastSeenMs > 0L && (nowTs - dev.lastSeenMs) <= DeviceInstallTracker.ONLINE_WINDOW_MS
                                    val isRecent = dev.lastSeenMs > 0L && (nowTs - dev.lastSeenMs) <= 86_400_000L
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(wp.field)
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        isOnline -> greenInk
                                                        isRecent -> wp.amber
                                                        else -> wp.muted.copy(alpha = 0.5f)
                                                    },
                                                ),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = dev.displayName,
                                                    color = wp.ink,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                Text(
                                                    text = "v${dev.appVersionName}",
                                                    color = greenInk,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                            Text(
                                                text = "${dev.deviceModel} · ${dev.androidVersion}",
                                                color = wp.ink.copy(alpha = 0.85f),
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${dev.email} · ${formatRelativeSeen(dev.lastSeenMs, nowTs)}",
                                                color = wp.muted,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .sizeIn(minWidth = 38.dp, minHeight = 38.dp)
                                                .clip(CircleShape)
                                                .clickable { onRemoveDevice(dev.installId) },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = "Remove device record",
                                                tint = wp.muted,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = wp.line)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showAdminForm = !showAdminForm }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Publish update to all users (Admin)",
                            color = wp.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (showAdminForm) "Hide" else "Edit",
                            color = wp.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    AnimatedVisibility(
                        visible = showAdminForm,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WaTextField(
                                    value = draftVer,
                                    onValueChange = { draftVer = it.take(32) },
                                    placeholder = "1.0.0",
                                    dark = wp.isDark,
                                    modifier = Modifier.weight(1f),
                                    height = 44.dp,
                                )
                                WaTextField(
                                    value = draftBuild,
                                    onValueChange = { draftBuild = it.filter { c -> c.isDigit() }.take(7) },
                                    placeholder = "Build #",
                                    dark = wp.isDark,
                                    modifier = Modifier.width(96.dp),
                                    height = 44.dp,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                )
                            }
                            WaTextField(
                                value = draftApkUrl,
                                onValueChange = { draftApkUrl = it.take(512) },
                                placeholder = "https://.../WatchParty.apk",
                                dark = wp.isDark,
                                modifier = Modifier.fillMaxWidth(),
                                height = 44.dp,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            )
                            WaTextField(
                                value = draftPageUrl,
                                onValueChange = { draftPageUrl = it.take(512) },
                                placeholder = "Download page URL (optional)",
                                dark = wp.isDark,
                                modifier = Modifier.fillMaxWidth(),
                                height = 44.dp,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            )
                            WaTextField(
                                value = draftNotes,
                                onValueChange = { draftNotes = it.take(600) },
                                placeholder = "Release notes…",
                                dark = wp.isDark,
                                modifier = Modifier.fillMaxWidth(),
                                height = 44.dp,
                            )
                            GradientButton(
                                text = if (state.publishing) "Publishing…" else "Publish Update",
                                enabled = !state.publishing,
                                onClick = {
                                    val parsedCode = draftBuild.toIntOrNull() ?: 0
                                    onPublishUpdate(
                                        parsedCode,
                                        draftVer,
                                        draftApkUrl,
                                        draftPageUrl,
                                        draftNotes,
                                    ) { err ->
                                        if (err == null) {
                                            Toast.makeText(context, "Update published", Toast.LENGTH_SHORT).show()
                                            showAdminForm = false
                                        } else {
                                            Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                height = 42.dp,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.downloading,
            ) {
                Text(stringResource(R.string.action_close), color = wp.muted)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeHeroCard() {
    val wp = LocalWpColors.current
    Box(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .iosGlassSurface(
                shape = RoundedCornerShape(22.dp),
                dark = wp.isDark,
                accentBorder = wp.accent.copy(alpha = 0.42f),
                strong = false,
            )
            .drawBehind {
                drawCircle(
                    color = wp.accent.copy(alpha = if (wp.isDark) 0.14f else 0.10f),
                    radius = size.width * 0.44f,
                    center = Offset(size.width * 0.94f, size.height * 0.04f),
                )
            }
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(Brush.linearGradient(listOf(Wa.Accent, Wa.AccentDeep))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Watch together, perfectly in sync",
                        color = wp.ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Play on one phone — stay synced with clear voice chat.",
                        color = wp.muted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FeaturePill(text = "YouTube & Spotify", icon = null, dark = wp.isDark)
                FeaturePill(text = "Live Voice", icon = null, dark = wp.isDark)
                FeaturePill(text = "Auto-Sync", icon = null, dark = wp.isDark)
            }
        }
    }
}

@Composable
private fun GoogleSyncCard(
    account: GoogleAccountState,
    friends: List<SavedFriendPair>,
    nowMs: Long,
    displayName: String,
    onNameChange: (String) -> Unit,
    onSignIn: (Activity) -> Unit,
    onSignOut: (Activity?) -> Unit,
    onClearError: () -> Unit,
    onJoinSelfRoom: () -> Unit,
    onAddFriend: (String, (String?) -> Unit) -> Unit,
    onJoinFriend: (SavedFriendPair) -> Unit,
    onRemoveFriend: (String) -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    SectionCard(
        modifier = Modifier.padding(horizontal = 16.dp),
        dark = LocalWpColors.current.isDark,
        padding = 16.dp,
    ) {
        val wp = LocalWpColors.current
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionLabel("Google sync", dark = wp.isDark)
            Text(
                text = if (account.signedIn) "Connected" else "Instant sync",
                color = wp.accent,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Spacer(Modifier.height(8.dp))

        if (!account.signedIn) {
            Text(
                text = "Sign in with Google and add a friend's email once to join synced rooms in one tap.",
                color = wp.muted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(12.dp))
            GradientButton(
                text = if (account.loading) "Signing in…" else "Sign in with Google",
                enabled = !account.loading && activity != null,
                onClick = {
                    onClearError()
                    activity?.let(onSignIn)
                },
                modifier = Modifier.fillMaxWidth(),
                height = 48.dp,
                leadingIcon = Icons.Filled.Email,
            )
        } else {
            GoogleSignedInContent(
                account = account,
                friends = friends,
                nowMs = nowMs,
                displayName = displayName,
                onNameChange = onNameChange,
                onSignOut = { onSignOut(activity) },
                onJoinSelfRoom = onJoinSelfRoom,
                onAddFriend = onAddFriend,
                onJoinFriend = onJoinFriend,
                onRemoveFriend = onRemoveFriend,
            )
        }

        val err = account.error
        if (!err.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = err,
                color = if (wp.isDark) Color(0xFFFF7A8A) else Wa.Red,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
        }
    }
}

@Composable
private fun GoogleSignedInContent(
    account: GoogleAccountState,
    friends: List<SavedFriendPair>,
    nowMs: Long,
    displayName: String,
    onNameChange: (String) -> Unit,
    onSignOut: () -> Unit,
    onJoinSelfRoom: () -> Unit,
    onAddFriend: (String, (String?) -> Unit) -> Unit,
    onJoinFriend: (SavedFriendPair) -> Unit,
    onRemoveFriend: (String) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var friendEmail by remember { mutableStateOf("") }
    var savingFriend by remember { mutableStateOf(false) }
    var showEditName by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("") }

    fun submitFriend() {
        if (savingFriend || !friendEmail.contains("@")) return
        savingFriend = true
        focusManager.clearFocus()
        onAddFriend(friendEmail) { err ->
            savingFriend = false
            if (err == null) {
                friendEmail = ""
                Toast.makeText(context, "Friend added — ready to sync on both phones", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val effectiveDisplayName = displayName.ifBlank { account.displayName.ifBlank { "Signed in" } }

    val wp = LocalWpColors.current
    val errorInk = if (wp.isDark) Color(0xFFFF7A8A) else Wa.Red
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .iosGlassSurface(RoundedCornerShape(14.dp), dark = wp.isDark)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(online = true, size = 8.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = effectiveDisplayName,
                    color = wp.ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
                        .clip(CircleShape)
                        .clickable {
                            draftName = effectiveDisplayName
                            showEditName = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "Edit name",
                        tint = wp.muted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = account.email,
                color = wp.muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Sign out",
            color = errorInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onSignOut)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }

    if (showEditName) {
        AlertDialog(
            onDismissRequest = { showEditName = false },
            shape = RoundedCornerShape(28.dp),
            containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = { Text("Edit display name") },
            text = {
                WaTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(24) },
                    placeholder = "Your name",
                    dark = wp.isDark,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            val clean = draftName.trim()
                            if (clean.isNotBlank()) onNameChange(clean)
                            showEditName = false
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = draftName.trim()
                    if (clean.isNotBlank()) onNameChange(clean)
                    showEditName = false
                }) {
                    Text("Save", color = wp.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditName = false }) {
                    Text("Cancel", color = wp.muted)
                }
            },
        )
    }

    Spacer(Modifier.height(14.dp))

    SectionLabel("Friends", dark = wp.isDark)
    Spacer(Modifier.height(8.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        WaTextField(
            value = friendEmail,
            onValueChange = { friendEmail = it.take(160) },
            placeholder = "friend@gmail.com",
            dark = wp.isDark,
            modifier = Modifier.weight(1f),
            height = 50.dp,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submitFriend() }),
            leading = {
                Icon(
                    Icons.Filled.Email,
                    contentDescription = null,
                    tint = wp.accent,
                    modifier = Modifier.size(18.dp),
                )
            },
        )
        Spacer(Modifier.width(8.dp))
        GradientButton(
            text = if (savingFriend) "…" else "Add",
            enabled = !savingFriend && friendEmail.contains("@"),
            onClick = { submitFriend() },
            modifier = Modifier.width(74.dp),
            height = 50.dp,
        )
    }

    if (friends.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            friends.forEach { friend ->
                val activeDelta = nowMs - friend.friendActiveAtMs
                val isLiveInRoom = friend.friendActiveAtMs > 0L &&
                    activeDelta in -30_000L until HOME_LIVE_TTL_MS
                FriendPairRow(
                    friend = friend,
                    isLiveInRoom = isLiveInRoom,
                    onJoin = { onJoinFriend(friend) },
                    onRemove = { onRemoveFriend(friend.id) },
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    Text(
        text = "Add a friend's Gmail once — they'll appear automatically on both phones. Tap Join to start.",
        color = wp.muted,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    )

    Spacer(Modifier.height(12.dp))
    HorizontalDivider(color = wp.line)
    Spacer(Modifier.height(10.dp))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hyperClickable(enabled = account.selfRoomCode.isNotBlank(), pressedScale = 0.98f, onClick = onJoinSelfRoom)
            .iosGlassSurface(RoundedCornerShape(16.dp), dark = wp.isDark)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(wp.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = wp.accent,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "Personal Sync Room",
                color = wp.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Use when both devices share the same Google account",
                color = wp.muted,
                fontSize = 10.5.sp,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = wp.muted,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun FriendPairRow(
    friend: SavedFriendPair,
    isLiveInRoom: Boolean,
    onJoin: () -> Unit,
    onRemove: () -> Unit,
) {
    val wp = LocalWpColors.current
    val greenInk = if (wp.isDark) Wa.Green else Wa.GreenDark
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hyperClickable(pressedScale = 0.98f, onClick = onJoin)
            .iosGlassSurface(
                shape = RoundedCornerShape(18.dp),
                dark = wp.isDark,
                accentBorder = if (isLiveInRoom) wp.accent else null,
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InitialsAvatar(
            name = friend.friendLabel,
            size = 38.dp,
            colors = if (isLiveInRoom) {
                listOf(Wa.Accent, Wa.AccentDeep)
            } else {
                listOf(Color(0xFF334155), Color(0xFF1E293B))
            },
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = friend.friendLabel,
                    color = wp.ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isLiveInRoom) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Wa.Green.copy(alpha = 0.18f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusDot(online = true, size = 6.dp)
                        Text(
                            text = "In room",
                            color = greenInk,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            Text(
                text = friend.friendEmail,
                color = wp.muted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        GradientButton(
            text = stringResource(R.string.action_join),
            enabled = true,
            onClick = onJoin,
            modifier = Modifier.widthIn(min = 68.dp),
            height = 36.dp,
        )
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 42.dp, minHeight = 42.dp)
                .clip(CircleShape)
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Remove friend",
                tint = wp.muted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun BackgroundKeepAliveCard(
    status: KeepAliveStatus,
    onEnableBatteryUnrestricted: () -> Unit,
    onEnableNotifications: () -> Unit,
    onOpenAutostart: () -> Unit,
) {
    val wp = LocalWpColors.current
    val allCoreGranted = status.batteryUnrestricted && status.notificationsGranted

    if (allCoreGranted) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .iosGlassSurface(
                    shape = RoundedCornerShape(18.dp),
                    dark = wp.isDark,
                    accentBorder = Wa.Green.copy(alpha = 0.28f),
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(online = true, size = 8.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Background Playback Active",
                    color = wp.ink,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Optimized for screen-off sync and voice calls",
                    color = wp.muted,
                    fontSize = 10.5.sp,
                )
            }
            if (status.hasOemAutostartScreen) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(wp.accentSoft)
                        .border(1.dp, wp.accent.copy(alpha = 0.34f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenAutostart)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Autostart",
                        color = wp.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        return
    }

    SectionCard(
        modifier = Modifier.padding(horizontal = 16.dp),
        dark = wp.isDark,
        padding = 16.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionLabel("Background reliability", dark = wp.isDark)
            Text(
                text = "Recommended",
                color = if (wp.isDark) Wa.Green else Wa.GreenDark,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Allow unrestricted battery and autostart so voice calls, synced playback, and invites stay active in the background.",
            color = wp.muted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
        )
        Spacer(Modifier.height(12.dp))

        KeepAliveActionRow(
            title = "Battery: Unrestricted",
            subtitle = if (status.batteryUnrestricted) "Enabled · Protected from sleep" else "Tap to allow unrestricted background usage",
            enabled = status.batteryUnrestricted,
            actionLabel = if (status.batteryUnrestricted) "ON" else "Allow",
            onClick = onEnableBatteryUnrestricted,
        )

        if (!status.notificationsGranted) {
            Spacer(Modifier.height(8.dp))
            KeepAliveActionRow(
                title = "Notifications",
                subtitle = "Required for friend invites and active call alerts",
                enabled = false,
                actionLabel = "Allow",
                onClick = onEnableNotifications,
            )
        }

        Spacer(Modifier.height(8.dp))
        KeepAliveActionRow(
            title = "${status.oemLabel} Autostart",
            subtitle = if (status.hasOemAutostartScreen) {
                "Open to enable background autostart"
            } else {
                "Check App Info → Battery & background usage"
            },
            enabled = false,
            actionLabel = "Open",
            onClick = onOpenAutostart,
        )
    }
}

@Composable
private fun KeepAliveActionRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
) {
    val wp = LocalWpColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .iosGlassSurface(
                shape = RoundedCornerShape(14.dp),
                dark = wp.isDark,
                accentBorder = if (enabled) Wa.Green.copy(alpha = 0.36f) else null,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(online = enabled, size = 8.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = wp.ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = wp.muted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        val greenInk = if (wp.isDark) Wa.Green else Wa.GreenDark
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (enabled) Wa.Green.copy(alpha = 0.16f) else wp.accent)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = actionLabel,
                color = if (enabled) greenInk else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

