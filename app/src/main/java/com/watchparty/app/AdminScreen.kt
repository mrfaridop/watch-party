package com.watchparty.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.watchparty.app.core.keepalive.PresenceService
import com.watchparty.app.core.voice.AdminLiveTalkManager
import com.watchparty.app.core.voice.AdminLiveTalkRole
import com.watchparty.app.core.voice.AdminLiveTalkState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class DeviceFilter(val label: String) {
    ALL("All"),
    ONLINE("Online"),
    OFFLINE("Offline"),
    LOW_BATTERY("Low Battery"),
    ACTIVE_24H("Active 24h"),
    OUTDATED("Outdated"),
    BLOCKED("Blocked"),
    ADMINS("Admins"),
}

private fun formatAdminRelativeSeen(lastSeenMs: Long, nowMs: Long): String {
    if (lastSeenMs <= 0L) return "Unknown"
    val diffSec = ((nowMs - lastSeenMs).coerceAtLeast(0L)) / 1000L
    return when {
        diffSec < 90L -> "Just now"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}

private val GlassBgBase = IosGlass.DarkBg
private val GlassAccent = IosGlass.Blue
private val GlassEmerald = IosGlass.OnlineGreen
private val GlassCyan = IosGlass.Cyan
private val GlassViolet = IosGlass.Purple
private val GlassAmber = IosGlass.Amber
private val GlassRose = IosGlass.Rose
private val GlassPurple = IosGlass.Purple
private val GlassFill = IosGlass.DarkGlass
private val GlassFillStrong = IosGlass.DarkGlassStrong
private val GlassAccentBrush = Brush.linearGradient(
    colors = listOf(IosGlass.Blue, IosGlass.BlueDeep),
)

@Composable
private fun Modifier.glassSurface(
    shape: Shape,
    accentBorder: Color? = null,
    strong: Boolean = false,
): Modifier = iosGlassSurface(
    shape = shape,
    dark = LocalWpColors.current.isDark,
    accentBorder = accentBorder,
    strong = strong,
)

private fun formatCleanDeviceModel(raw: String): String {
    val clean = raw.trim().replace(Regex("\\s+"), " ")
    if (clean.isBlank()) return "Android Device"
    val stripped = clean
        .replace(Regex("(?i)^([A-Z0-9]+)\\s+MOBILE\\s+LIMITED\\s+\\1\\b"), "$1")
        .replace(Regex("(?i)\\bMOBILE\\s+LIMITED\\b"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    val parts = stripped.split(" ")
    val dedup = buildList<String> {
        for (p in parts) {
            if (isEmpty() || !last().equals(p, ignoreCase = true)) add(p)
        }
    }
    return dedup.joinToString(" ").ifBlank { clean }
}

private fun deviceInitials(name: String): String = name
    .trim()
    .split(" ")
    .filter { it.isNotBlank() }
    .take(2)
    .joinToString("") { it.first().uppercase() }
    .ifBlank { "WP" }

private fun avatarGradientFor(uid: String, isOwner: Boolean, isBlocked: Boolean): Brush {
    if (isBlocked) return Brush.linearGradient(listOf(IosGlass.Rose, Color(0xFF8C1D18)))
    if (isOwner) return Brush.linearGradient(listOf(IosGlass.Blue, IosGlass.BlueDeep))
    val palettes = listOf(
        listOf(IosGlass.Blue, IosGlass.BlueDeep),
        listOf(Color(0xFF5E5CE6), Color(0xFF3634A3)),
        listOf(IosGlass.Purple, Color(0xFF8944AB)),
        listOf(Color(0xFFFF9F0A), Color(0xFFC93400)),
        listOf(Color(0xFF32ADE6), Color(0xFF007AFF)),
    )
    val idx = (uid.hashCode() and Int.MAX_VALUE) % palettes.size
    return Brush.linearGradient(palettes[idx])
}

@Composable
private fun GlassAmbientBackdrop() {
    IosGlassBackdrop(dark = LocalWpColors.current.isDark)
}

@Composable
private fun GlassSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    IosSegmentedBar(
        labels = labels,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        dark = LocalWpColors.current.isDark,
        pillStyle = true,
        height = 34.dp,
        fontSize = 12.sp,
    )
}

@Composable
fun AdminScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val updateState by vm.updateState.collectAsState()
    val devicesState by vm.installedDevicesState.collectAsState()
    val adminState by vm.adminControlState.collectAsState()
    val googleAccount by vm.googleAccount.collectAsState()
    val presenceActive by PresenceService.runningFlow.collectAsState()
    val liveTalkState by vm.adminLiveTalkState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(DeviceFilter.ALL) }
    var blockTarget by remember { mutableStateOf<InstalledDeviceInfo?>(null) }
    var blockReasonDraft by remember { mutableStateOf("Policy violation") }
    var deleteTarget by remember { mutableStateOf<InstalledDeviceInfo?>(null) }
    var callStatusTarget by remember { mutableStateOf<InstalledDeviceInfo?>(null) }
    var networkStatusTarget by remember { mutableStateOf<InstalledDeviceInfo?>(null) }
    var liveRefreshPingMs by remember { mutableLongStateOf(0L) }
    var liveRefreshTimedOut by remember { mutableStateOf(false) }
    var pendingMicTarget by remember { mutableStateOf<InstalledDeviceInfo?>(null) }
    var keepAliveStatus by remember { mutableStateOf(BackgroundKeepAlive.readStatus(context)) }
    var pingingOnline by remember { mutableStateOf(false) }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val pending = pendingMicTarget
        pendingMicTarget = null
        if (granted && pending != null) {
            vm.startAdminLiveTalk(pending)
        } else if (!granted) {
            Toast.makeText(context, "Microphone permission required to talk.", Toast.LENGTH_SHORT).show()
        }
    }

    val requestLiveTalkFor: (InstalledDeviceInfo) -> Unit = { dev ->
        if (!liveTalkState.active || liveTalkState.peerUid != dev.uid) {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                vm.startAdminLiveTalk(dev)
            } else {
                pendingMicTarget = dev
                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        vm.refreshAllAdminData()
    }

    LaunchedEffect(callStatusTarget?.installId, liveRefreshPingMs) {
        if (callStatusTarget != null && liveRefreshPingMs > 0L) {
            liveRefreshTimedOut = false
            delay(9_000L)
            liveRefreshTimedOut = true
        }
    }

    DisposableEffect(Unit) {
        vm.startAdminLiveDevices()
        onDispose {
            vm.stopAdminLiveDevices()
        }
    }

    val lifecycleOwner = context as? LifecycleOwner
    DisposableEffect(lifecycleOwner, context) {
        val lifecycle = lifecycleOwner?.lifecycle
        if (lifecycle == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    keepAliveStatus = BackgroundKeepAlive.readStatus(context)
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
    }

    val wp = LocalWpColors.current
    val dark = wp.isDark
    val sheetBg = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet
    val cyanInk = if (dark) GlassCyan else Color(0xFF0077B6)
    val greenInk = if (dark) GlassEmerald else Color(0xFF0E7A36)

    SystemBars(light = !dark, color = wp.bg)

    var nowTs by remember { mutableLongStateOf(ServerClock.nowMs()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000L)
            nowTs = ServerClock.nowMs()
        }
    }
    LaunchedEffect(devicesState.lastLoadedAtMs) {
        nowTs = ServerClock.nowMs()
    }
    val hasActiveCallOrCam = remember(devicesState.devices, callStatusTarget) {
        callStatusTarget != null || devicesState.devices.any {
            it.callStatus == "sim" ||
                it.callStatus == "voip" ||
                it.cameraStatus == "on" ||
                (it.screenState.isNotEmpty() && it.screenStateSinceMs > 0L)
        }
    }
    var liveTimerNowMs by remember { mutableLongStateOf(ServerClock.nowMs()) }
    LaunchedEffect(hasActiveCallOrCam, devicesState.lastLoadedAtMs) {
        liveTimerNowMs = ServerClock.nowMs()
        if (!hasActiveCallOrCam) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            liveTimerNowMs = ServerClock.nowMs()
        }
    }
    val blockedUids = remember(adminState.blockedUsers) { adminState.blockedUsers.map { it.uid }.toSet() }
    val coAdminUids = remember(adminState.coAdmins) { adminState.coAdmins.map { it.uid }.toSet() }
    val latestBuildCode = maxOf(updateState.currentVersionCode, updateState.latestRelease?.versionCode ?: 0)
    val overviewScroll = rememberScrollState()
    val devicesListState = rememberLazyListState()
    val controlsScroll = rememberScrollState()
    val updatesScroll = rememberScrollState()

    Box(modifier = Modifier.fillMaxSize()) {
        GlassAmbientBackdrop()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        ) {
            // ---- Floating Frosted Glass Top Bar ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
                    .glassSurface(RoundedCornerShape(26.dp), strong = true)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .glassSurface(CircleShape)
                        .hyperClickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = wp.ink,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Admin Dashboard",
                        color = wp.ink,
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(greenInk),
                        )
                        Text(
                            text = if (adminState.isPrimaryAdmin) {
                                "Primary Owner · v${updateState.currentVersionName}"
                            } else {
                                "Co-Admin · v${updateState.currentVersionName}"
                            },
                            color = wp.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .glassSurface(CircleShape)
                        .hyperClickable(
                            enabled = !devicesState.loading && !adminState.loadingAdminData,
                            onClick = { vm.refreshAllAdminData() },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (devicesState.loading || adminState.loadingAdminData) {
                        CircularProgressIndicator(
                            color = wp.accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh",
                            tint = wp.accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            // ---- Glass Segmented Navigation Tabs ----
            val tabs = listOf("Overview", "Devices", "Controls", "Updates")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
            ) {
                GlassSegmentedTabs(
                    labels = tabs,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
            }

            // ---- Tab Body (independent preserved scroll states & LazyColumn virtualization for Devices) ----
            AnimatedContent(
                targetState = selectedTab,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(initialScale = 0.985f, animationSpec = tween(180))) togetherWith
                        fadeOut(tween(120))
                },
                label = "adminTabBody",
            ) { activeAdminTab ->
                when (activeAdminTab) {
                    0 -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(overviewScroll)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AdminOverviewTab(
                            devices = devicesState.devices,
                            nowTs = nowTs,
                            latestBuildCode = latestBuildCode,
                            blockedUids = blockedUids,
                            blockedCount = adminState.blockedUsers.size,
                            coAdminCount = adminState.coAdmins.size,
                            settings = adminState.remoteSettings,
                            keepAliveStatus = keepAliveStatus,
                            presenceActive = presenceActive,
                            pingingOnline = pingingOnline,
                            onPingOnlineNow = {
                                if (!pingingOnline) {
                                    pingingOnline = true
                                    vm.forcePresenceHeartbeatNow { ok ->
                                        pingingOnline = false
                                        keepAliveStatus = BackgroundKeepAlive.readStatus(context)
                                        Toast.makeText(
                                            context,
                                            if (ok) "Device online & synced!" else "Check-in attempted — check network.",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                            onOpenBattery = { BackgroundKeepAlive.requestIgnoreBatteryOptimizations(context) },
                            onOpenExactAlarms = { BackgroundKeepAlive.openExactAlarmSettings(context) },
                            onOpenOemBattery = { BackgroundKeepAlive.openOemBatterySaver(context) },
                            onOpenAutostart = { BackgroundKeepAlive.openOemAutostartOrAppSettings(context) },
                        )
                    }

                    1 -> AdminDevicesTab(
                        listState = devicesListState,
                        devicesState = devicesState,
                        adminState = adminState,
                        myUid = googleAccount.uid,
                        nowTs = nowTs,
                        latestBuildCode = latestBuildCode,
                        blockedUids = blockedUids,
                        coAdminUids = coAdminUids,
                        searchQuery = searchQuery,
                        onSearchChange = { searchQuery = it },
                        activeFilter = activeFilter,
                        onFilterChange = { activeFilter = it },
                        onBlockClick = { dev ->
                            blockTarget = dev
                            blockReasonDraft = "Blocked by Admin"
                        },
                        onUnblockClick = { uid ->
                            vm.unblockUser(uid) { err ->
                                Toast.makeText(context, err ?: "User unblocked.", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onMakeCoAdmin = { dev ->
                            vm.addCoAdmin(dev.uid, dev.email, dev.displayName) { err ->
                                Toast.makeText(context, err ?: "${dev.displayName} is now a Co-Admin.", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onRemoveCoAdmin = { uid ->
                            vm.removeCoAdmin(uid) { err ->
                                Toast.makeText(context, err ?: "Co-Admin removed.", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDeleteDevice = { dev ->
                            deleteTarget = dev
                        },
                        liveTalkState = liveTalkState,
                        onCallStatusClick = { dev ->
                            callStatusTarget = dev
                            liveRefreshPingMs = ServerClock.nowMs()
                            liveRefreshTimedOut = false
                            if (dev.uid == googleAccount.uid) {
                                vm.forcePresenceHeartbeatNow()
                            } else {
                                vm.requestDeviceLiveAppsRefresh(dev.installId)
                            }
                        },
                        onNetworkStatusClick = { dev ->
                            networkStatusTarget = dev
                        },
                        onMicClick = { dev ->
                            requestLiveTalkFor(dev)
                        },
                        onCleanDuplicates = {
                            vm.cleanDuplicateInstalledDevices { removedCount, err ->
                                val msg = when {
                                    err != null -> "Cleanup error: $err"
                                    removedCount > 0 -> "Removed $removedCount duplicate device(s)."
                                    else -> "No duplicates found."
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        liveTimerNowMs = liveTimerNowMs,
                    )

                    2 -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(controlsScroll)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AdminControlsTab(
                            currentSettings = adminState.remoteSettings,
                            saving = adminState.savingSettings,
                            currentBuildCode = updateState.currentVersionCode,
                            onSave = { draft, regenBroadcast ->
                                vm.saveAdminRemoteSettings(draft, regenBroadcast) { err ->
                                    Toast.makeText(
                                        context,
                                        err ?: "Admin controls saved live.",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                    }

                    3 -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(updatesScroll)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AdminUpdatesTab(
                            state = updateState,
                            onPublish = { code, ver, apkUrl, pageUrl, notes ->
                                vm.publishAppUpdate(code, ver, apkUrl, pageUrl, notes) { err ->
                                    Toast.makeText(
                                        context,
                                        err ?: "Update v$ver published.",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        )
                    }
                }
            }
        }
        if (liveTalkState.active && liveTalkState.role == AdminLiveTalkRole.CALLER) {
            FloatingLiveTalkOverlay(
                liveTalkState = liveTalkState,
                onToggleMute = { vm.toggleAdminLiveTalkMute() },
                onToggleSpeaker = { vm.toggleAdminLiveTalkSpeaker() },
                onEndTalk = { vm.endAdminLiveTalk() },
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .zIndex(20f),
            )
        }
    }

    // ---- Confirm Block Dialog ----
    val target = blockTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { blockTarget = null },
            shape = RoundedCornerShape(28.dp),
            containerColor = sheetBg,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = {
                Text(
                    text = "Block ${target.displayName}?",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${target.email}\nBlocked users cannot join rooms or send messages.",
                        color = wp.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    WaTextField(
                        value = blockReasonDraft,
                        onValueChange = { blockReasonDraft = it.take(200) },
                        placeholder = "Reason (optional)",
                        dark = dark,
                        modifier = Modifier.fillMaxWidth(),
                        height = 44.dp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val chosen = target
                        blockTarget = null
                        vm.blockUser(chosen.uid, chosen.email, chosen.displayName, blockReasonDraft) { err ->
                            Toast.makeText(context, err ?: "${chosen.displayName} blocked!", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("Block User", color = wp.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { blockTarget = null }) {
                    Text("Cancel", color = wp.muted)
                }
            },
        )
    }
    // ---- Confirm Delete Device Dialog ----
    val delDev = deleteTarget
    if (delDev != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            shape = RoundedCornerShape(28.dp),
            containerColor = sheetBg,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = {
                Text(
                    text = "Remove ${delDev.displayName}'s device?",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "${delDev.deviceModel} (${delDev.email})\nThis only clears this device telemetry entry. It will re-register if that phone opens Watch Party again.",
                    color = wp.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val chosen = delDev
                        deleteTarget = null
                        vm.removeInstalledDevice(chosen.installId)
                        Toast.makeText(context, "Device entry removed.", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Remove", color = wp.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Cancel", color = wp.muted)
                }
            },
        )
    }

    // ---- Admin Live Talk Error Dialog (active call uses draggable floating overlay above) ----
    if (!liveTalkState.active && liveTalkState.error != null) {
        AlertDialog(
            onDismissRequest = { vm.dismissAdminLiveTalkError() },
            shape = RoundedCornerShape(28.dp),
            containerColor = IosGlass.DarkSheet,
            titleContentColor = Color.White,
            textContentColor = Wa.DarkText,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFFF6B6B).copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        MicVectorIcon(
                            color = Color(0xFFFF6B6B),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Live Talk Error",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Error",
                            color = Color(0xFFFF6B6B),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            },
            text = {
                Text(
                    text = liveTalkState.error.orEmpty(),
                    color = Color(0xFFFFB4B4),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.dismissAdminLiveTalkError() }) {
                    Text(
                        text = "Close",
                        color = Wa.Green,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        )
    }

    // ---- Device Call Status & Real-Time Running Apps Dialog ----
    val activeCallTarget = callStatusTarget
    if (activeCallTarget != null) {
        val freshDev = devicesState.devices.firstOrNull { it.installId == activeCallTarget.installId }
            ?: activeCallTarget
        val statusColor = when (freshDev.callStatus) {
            "sim" -> Color(0xFFFF6B6B)
            "voip" -> Color(0xFFFFB74D)
            else -> Color(0xFF25D366)
        }
        val statusLabel = when (freshDev.callStatus) {
            "sim" -> "On Call"
            "voip" -> "Busy"
            else -> "Free"
        }
        val callDur = if (freshDev.callStatus == "sim" || freshDev.callStatus == "voip") {
            formatLiveStatusDuration(freshDev.callStatusSinceMs, liveTimerNowMs)
        } else {
            ""
        }
        val statusBadgeLabel = if (callDur.isNotEmpty()) "$statusLabel · $callDur" else statusLabel
        val isOwnTarget = freshDev.uid == googleAccount.uid
        val usageGranted = if (isOwnTarget) {
            DeviceInstallTracker.hasUsageAccessPermission(context)
        } else {
            freshDev.usageAccessGranted
        }
        val notifGranted = if (isOwnTarget) {
            com.watchparty.app.core.keepalive.LiveAppMonitorService.isAccessGranted(context)
        } else {
            freshDev.notifAccessGranted
        }
        val awaitingReply = liveRefreshPingMs > 0L &&
            freshDev.appsUpdatedAtMs < liveRefreshPingMs &&
            !liveRefreshTimedOut
        val syncAgeSec = if (freshDev.appsUpdatedAtMs > 0L) {
            ((nowTs - freshDev.appsUpdatedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            -1L
        }
        AlertDialog(
            onDismissRequest = {
                callStatusTarget = null
                liveRefreshPingMs = 0L
            },
            shape = RoundedCornerShape(28.dp),
            containerColor = sheetBg,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(statusColor.copy(alpha = 0.18f))
                            .border(1.dp, statusColor.copy(alpha = 0.45f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Call,
                            contentDescription = statusLabel,
                            tint = statusColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = freshDev.displayName,
                            color = wp.ink,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (awaitingReply) {
                                CircularProgressIndicator(
                                    color = cyanInk,
                                    strokeWidth = 1.6.dp,
                                    modifier = Modifier.size(10.dp),
                                )
                                Text(
                                    text = "Checking live…",
                                    color = cyanInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            } else {
                                val syncLabel = when {
                                    syncAgeSec in 0..10 -> "Live · just now"
                                    syncAgeSec in 11..59 -> "Live · ${syncAgeSec}s ago"
                                    freshDev.appsUpdatedAtMs > 0L -> "Synced ${formatAdminRelativeSeen(freshDev.appsUpdatedAtMs, nowTs)}"
                                    else -> "${formatCleanDeviceModel(freshDev.deviceModel)} · ${freshDev.androidVersion}"
                                }
                                Text(
                                    text = syncLabel,
                                    color = if (syncAgeSec in 0..59) greenInk else wp.muted,
                                    fontSize = 11.sp,
                                    fontWeight = if (syncAgeSec in 0..59) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    MiniBadge(text = statusBadgeLabel, color = statusColor)
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val camOn = freshDev.cameraStatus == "on"
                    val camOff = freshDev.cameraStatus == "off"
                    if (camOn || camOff) {
                        val camTint = if (camOn) wp.danger else wp.muted
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(camTint.copy(alpha = if (camOn) 0.16f else 0.10f))
                                .border(1.dp, camTint.copy(alpha = if (camOn) 0.50f else 0.28f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CameraStatusVectorIcon(
                                active = camOn,
                                color = camTint,
                                modifier = Modifier.size(14.dp),
                            )
                            val camDur = if (camOn) formatLiveStatusDuration(freshDev.cameraStatusSinceMs, liveTimerNowMs) else ""
                            val camBadgeLabel = when {
                                camOn && camDur.isNotEmpty() -> "Cam On · $camDur"
                                camOn -> "Cam On"
                                else -> "Cam Off"
                            }
                            Text(
                                text = when {
                                    camOn && camDur.isNotEmpty() -> "Camera is currently ON ($camDur)"
                                    camOn -> "Camera is currently ON"
                                    else -> "Camera is OFF"
                                },
                                color = wp.ink,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            MiniBadge(
                                text = camBadgeLabel,
                                color = camTint,
                            )
                        }
                    }
                    if (freshDev.screenState.isNotEmpty()) {
                        val sState = freshDev.screenState
                        val sTint = when (sState) {
                            "on" -> greenInk
                            "locked" -> wp.amber
                            else -> Color(0xFF94A3B8)
                        }
                        val sDur = formatLiveStatusDuration(freshDev.screenStateSinceMs, liveTimerNowMs)
                        val sTag = when (sState) {
                            "on" -> "LIVE"
                            "locked" -> "LOCKED"
                            else -> "OFF"
                        }
                        val sHeadline = when (sState) {
                            "on" -> if (sDur.isNotEmpty()) "Screen On · $sDur" else "Screen On"
                            "locked" -> if (sDur.isNotEmpty()) "Locked · $sDur" else "Locked"
                            else -> if (sDur.isNotEmpty()) "Screen Off · $sDur" else "Screen Off"
                        }
                        val sDetail = when (sState) {
                            "on" -> "Display: Awake · Keyguard: Unlocked"
                            "locked" -> "Display: Awake · Keyguard: Locked"
                            else -> "Display: Asleep · Keyguard: Locked"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(sTint.copy(alpha = if (sState == "off") 0.10f else 0.16f))
                                .border(1.dp, sTint.copy(alpha = if (sState == "off") 0.28f else 0.48f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ScreenStatusVectorIcon(
                                state = sState,
                                color = sTint,
                                modifier = Modifier.size(14.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = sHeadline,
                                    color = wp.ink,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = sDetail,
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                )
                            }
                            MiniBadge(text = sTag, color = sTint)
                        }
                    }
                    if (usageGranted) {
                        Text(
                            text = "On Screen Right Now",
                            color = wp.ink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (freshDev.currentApp.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(greenInk.copy(alpha = 0.16f))
                                    .border(1.dp, greenInk.copy(alpha = 0.48f), RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(greenInk),
                                )
                                Text(
                                    text = freshDev.currentApp,
                                    color = wp.ink,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                MiniBadge(text = "LIVE", color = greenInk)
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(wp.card)
                                    .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "No app open (Home screen / Screen off)",
                                    color = wp.muted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    if (usageGranted || notifGranted) {
                        Text(
                            text = "Running in Background Now",
                            color = wp.ink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (freshDev.runningApps.isNotEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                freshDev.runningApps.forEachIndexed { idx, appName ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(wp.card)
                                            .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(cyanInk.copy(alpha = 0.20f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                color = cyanInk,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        Text(
                                            text = appName,
                                            color = wp.ink,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(wp.card)
                                    .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "No background apps running right now.",
                                    color = wp.muted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }

                    if (!usageGranted) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x14FFB74D))
                                .border(1.dp, Color(0x40FFB74D), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Usage Access permission not enabled on this phone.",
                                color = if (dark) GlassAmber else Color(0xFFB45309),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 16.sp,
                            )
                            Text(
                                text = "Enable Settings → Usage Access (and Share call status) on that phone to see the exact app open right now.",
                                color = wp.muted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                            if (isOwnTarget) {
                                Spacer(Modifier.height(2.dp))
                                MiniActionButton(
                                    text = "Enable Usage Access",
                                    tint = cyanInk,
                                    enabled = true,
                                    onClick = { DeviceInstallTracker.openUsageAccessSettings(context) },
                                )
                            }
                        }
                    } else if (!notifGranted) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(cyanInk.copy(alpha = 0.09f))
                                .border(1.dp, cyanInk.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Tip: Enable Background App Access (optional) on that phone for 100% live calls, music, navigation & downloads.",
                                color = wp.ink,
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp,
                            )
                            if (isOwnTarget) {
                                MiniActionButton(
                                    text = "Enable Live Access",
                                    tint = cyanInk,
                                    enabled = true,
                                    onClick = {
                                        com.watchparty.app.core.keepalive.LiveAppMonitorService.openSettings(context)
                                    },
                                )
                            }
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        liveRefreshPingMs = ServerClock.nowMs()
                        liveRefreshTimedOut = false
                        if (isOwnTarget) {
                            vm.forcePresenceHeartbeatNow {
                                vm.loadInstalledDevices()
                            }
                        } else {
                            vm.requestDeviceLiveAppsRefresh(freshDev.installId)
                        }
                    },
                ) {
                    Text("Refresh", color = cyanInk, fontWeight = FontWeight.SemiBold)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        callStatusTarget = null
                        liveRefreshPingMs = 0L
                    },
                ) {
                    Text("Close", color = (if (wp.isDark) Wa.Green else Wa.GreenDark), fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    networkStatusTarget?.let { targetDev ->
        val freshDev = devicesState.devices.firstOrNull { it.installId == targetDev.installId } ?: targetDev
        val isOwnTarget = freshDev.uid == googleAccount.uid
        val netColor = resolveNetworkToneColor(
            mode = freshDev.networkMode,
            bars = freshDev.networkBars,
            roaming = freshDev.networkRoaming,
            greenInk = greenInk,
            wp = wp,
        )
        val qualityText = networkQualityLabel(freshDev.networkBars)
        val barsDisplay = if (freshDev.networkBars in 0..4) "${freshDev.networkBars}/4 · $qualityText" else qualityText
        val dbmDisplay = if (freshDev.networkDbm in -160..-1) " (${freshDev.networkDbm} dBm)" else ""
        AlertDialog(
            onDismissRequest = { networkStatusTarget = null },
            shape = RoundedCornerShape(28.dp),
            containerColor = sheetBg,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = freshDev.displayName,
                            color = wp.ink,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Live Network Status · ${formatAdminRelativeSeen(freshDev.lastSeenMs, nowTs)}",
                            color = wp.muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    MiniNetworkStatusBadge(
                        mode = freshDev.networkMode,
                        name = freshDev.networkName,
                        type = freshDev.networkType,
                        bars = freshDev.networkBars,
                        roaming = freshDev.networkRoaming,
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val connLabel = when (freshDev.networkMode) {
                        "wifi" -> "Wi-Fi"
                        "mobile" -> listOf("Mobile Data", freshDev.networkType).filter { it.isNotBlank() }.joinToString(" · ")
                        "other" -> freshDev.networkType.ifBlank { "Wired" }
                        else -> "Unknown"
                    }
                    StatusPillRow("Connection", connLabel, freshDev.networkMode.isNotBlank())
                    StatusPillRow(
                        label = if (freshDev.networkMode == "wifi") "Network" else "SIM Carrier",
                        value = freshDev.networkName.ifBlank { if (freshDev.networkMode == "wifi") "Wi-Fi" else "SIM" },
                        active = freshDev.networkMode.isNotBlank(),
                    )
                    StatusPillRow(
                        label = "Signal Strength",
                        value = "$barsDisplay$dbmDisplay",
                        active = freshDev.networkBars >= 1,
                        warn = freshDev.networkBars in 1..2,
                    )
                    if (freshDev.networkMode == "mobile") {
                        StatusPillRow(
                            label = "Roaming",
                            value = if (freshDev.networkRoaming) "Active Roaming" else "Home Network",
                            active = true,
                            warn = freshDev.networkRoaming,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        if (isOwnTarget) {
                            vm.forcePresenceHeartbeatNow { vm.loadInstalledDevices() }
                        } else {
                            vm.requestDeviceLiveAppsRefresh(freshDev.installId)
                            Toast.makeText(context, "Requested live sync from ${freshDev.displayName}", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("Refresh", color = netColor, fontWeight = FontWeight.SemiBold)
                }
            },
            confirmButton = {
                TextButton(onClick = { networkStatusTarget = null }) {
                    Text("Close", color = greenInk, fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}

@Composable
private fun FloatingLiveTalkOverlay(
    liveTalkState: AdminLiveTalkState,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onEndTalk: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val overlayBg = if (dark) Color(0xF5101B21) else Color(0xF5F4F8FC)
    val pillBg = if (dark) Color(0xF50E191F) else Color(0xF5EEF4FA)
    val badgeColor = when {
        liveTalkState.targetConnected && liveTalkState.targetMicActive -> (if (wp.isDark) Wa.Green else Wa.GreenDark)
        liveTalkState.targetConnected || liveTalkState.remoteJoined -> wp.accent
        else -> wp.amber
    }
    val badgeLabel = when {
        liveTalkState.targetConnected && liveTalkState.targetMicActive -> "2-Way Live"
        liveTalkState.targetConnected || liveTalkState.remoteJoined -> "Connected"
        else -> "Calling…"
    }
    var minimized by remember(liveTalkState.callId) { mutableStateOf(false) }
    var offsetX by remember(liveTalkState.callId) { mutableFloatStateOf(0f) }
    var offsetY by remember(liveTalkState.callId) { mutableFloatStateOf(0f) }
    var initialized by remember(liveTalkState.callId) { mutableStateOf(false) }
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current

    BoxWithConstraints(modifier = modifier) {
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        val padPx = with(density) { 12.dp.toPx() }
        val bottomPadPx = with(density) { 28.dp.toPx() }
        val maxOffsetX = (maxW - overlaySize.width - padPx).coerceAtLeast(padPx)
        val maxOffsetY = (maxH - overlaySize.height - padPx).coerceAtLeast(padPx)
        val curPad by rememberUpdatedState(padPx)
        val curMaxX by rememberUpdatedState(maxOffsetX)
        val curMaxY by rememberUpdatedState(maxOffsetY)

        // Position bottom-right cleanly on first measure (no (0,0) frame flash), clamp cleanly when toggling/resizing
        LaunchedEffect(overlaySize, maxW, maxH, minimized) {
            if (overlaySize.width > 0 && overlaySize.height > 0) {
                if (!initialized) {
                    offsetX = (maxW - overlaySize.width - padPx).coerceIn(padPx, maxOffsetX)
                    offsetY = (maxH - overlaySize.height - bottomPadPx).coerceIn(padPx, maxOffsetY)
                    initialized = true
                } else {
                    offsetX = offsetX.coerceIn(padPx, maxOffsetX)
                    offsetY = offsetY.coerceIn(padPx, maxOffsetY)
                }
            }
        }

        val dragModifier = Modifier.pointerInput(liveTalkState.callId) {
            detectDragGestures { change, dragAmount ->
                change.consume()
                offsetX = (offsetX + dragAmount.x).coerceIn(curPad, curMaxX)
                offsetY = (offsetY + dragAmount.y).coerceIn(curPad, curMaxY)
            }
        }

        AnimatedContent(
            targetState = minimized,
            transitionSpec = {
                (fadeIn(tween(180)) + scaleIn(initialScale = 0.94f, animationSpec = tween(180))) togetherWith
                    fadeOut(tween(130))
            },
            modifier = Modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .graphicsLayer { alpha = if (initialized) 1f else 0f }
                .onSizeChanged { overlaySize = it },
            label = "liveTalkMinimize",
        ) { isMinimized ->
            if (isMinimized) {
                // Compact draggable floating pill
                Row(
                    modifier = Modifier
                        .shadow(14.dp, RoundedCornerShape(999.dp))
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillBg)
                        .border(1.dp, badgeColor.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                        .then(dragModifier)
                        .clickable {
                            // Clamp safely from right edge before expanding
                            offsetX = offsetX.coerceIn(padPx, (maxW - with(density) { 332.dp.toPx() } - padPx).coerceAtLeast(padPx))
                            minimized = false
                        }
                        .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(badgeColor.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        MicVectorIcon(color = badgeColor, modifier = Modifier.size(15.dp))
                    }
                    Column(modifier = Modifier.widthIn(max = 152.dp).padding(end = 2.dp)) {
                        Text(
                            text = liveTalkState.peerName.ifBlank { "Live Talk" },
                            color = wp.ink,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (liveTalkState.selfMuted) "Muted · Tap to open" else "$badgeLabel · Drag",
                            color = if (liveTalkState.selfMuted) wp.amber else badgeColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                (if (liveTalkState.selfMuted) wp.amber else wp.accent).copy(alpha = 0.2f),
                            )
                            .border(
                                1.dp,
                                (if (liveTalkState.selfMuted) wp.amber else wp.accent).copy(alpha = 0.5f),
                                RoundedCornerShape(999.dp),
                            )
                            .clickable { onToggleMute() }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (liveTalkState.selfMuted) "Unmute" else "Mute",
                            color = if (liveTalkState.selfMuted) wp.amber else wp.accent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(wp.danger.copy(alpha = 0.22f))
                            .border(1.dp, wp.danger.copy(alpha = 0.55f), CircleShape)
                            .clickable { onEndTalk() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "End Talk",
                            tint = wp.danger,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            } else {
                // Draggable full floating glass card
                Column(
                    modifier = Modifier
                        .width((maxWidth - 28.dp).coerceAtMost(332.dp))
                        .shadow(18.dp, RoundedCornerShape(26.dp))
                        .clip(RoundedCornerShape(26.dp))
                        .background(overlayBg)
                        .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(26.dp))
                        .then(dragModifier)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(wp.ink.copy(alpha = 0.22f)),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(badgeColor.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            MicVectorIcon(color = badgeColor, modifier = Modifier.size(18.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Live Talk · ${liveTalkState.peerName}",
                                color = wp.ink,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$badgeLabel · Drag to move",
                                color = badgeColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(wp.field)
                                .border(1.dp, wp.line, CircleShape)
                                .clickable { minimized = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(12.dp)
                                    .height(2.dp)
                                    .clip(RoundedCornerShape(1.dp))
                                    .background(wp.ink),
                            )
                        }
                    }

                    Text(
                        text = liveTalkState.statusText.ifBlank { "Connecting live audio…" },
                        color = wp.ink,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(wp.card)
                            .border(1.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = when {
                                    liveTalkState.remoteSpeaking -> "${liveTalkState.peerName} speaking…"
                                    liveTalkState.targetMicActive -> "${liveTalkState.peerName}'s mic ready"
                                    liveTalkState.targetConnected -> "${liveTalkState.peerName} listening"
                                    else -> "Ringing ${liveTalkState.peerName}'s phone…"
                                },
                                color = if (liveTalkState.remoteSpeaking) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.muted,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            MiniBadge(
                                text = if (liveTalkState.selfMuted) "Muted" else "Mic Live",
                                color = if (liveTalkState.selfMuted) wp.amber else (if (wp.isDark) Wa.Green else Wa.GreenDark),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val level = if (liveTalkState.remoteSpeaking) liveTalkState.remoteAudioLevel else 0f
                            for (idx in 0 until 16) {
                                val factor = ((idx % 4) + 1) * 0.25f
                                val barFrac = (0.18f + level * factor).coerceIn(0.18f, 1f)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height((18f * barFrac).dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(
                                            if (liveTalkState.remoteSpeaking) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.line,
                                        ),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                MiniActionButton(
                                    text = if (liveTalkState.selfMuted) "Unmute" else "Mute",
                                    tint = if (liveTalkState.selfMuted) wp.amber else wp.accent,
                                    enabled = true,
                                    onClick = onToggleMute,
                                )
                            }
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                MiniActionButton(
                                    text = if (liveTalkState.speakerOn) "Speaker" else "Earpiece",
                                    tint = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                                    enabled = true,
                                    onClick = onToggleSpeaker,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { minimized = true }) {
                            Text(
                                text = "Minimize",
                                color = wp.muted,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(onClick = onEndTalk) {
                            Text(
                                text = "End Talk",
                                color = wp.danger,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdminOverviewTab(
    devices: List<InstalledDeviceInfo>,
    nowTs: Long,
    latestBuildCode: Int,
    blockedUids: Set<String>,
    blockedCount: Int,
    coAdminCount: Int,
    settings: AdminRemoteSettings,
    keepAliveStatus: KeepAliveStatus,
    presenceActive: Boolean,
    pingingOnline: Boolean,
    onPingOnlineNow: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenExactAlarms: () -> Unit,
    onOpenOemBattery: () -> Unit,
    onOpenAutostart: () -> Unit,
) {
    val wp = LocalWpColors.current
    val total = devices.size
    val onlineNow = devices.count {
        it.uid !in blockedUids &&
            it.lastSeenMs > 0L &&
            (nowTs - it.lastSeenMs) <= DeviceInstallTracker.ONLINE_WINDOW_MS
    }
    val active24h = devices.count { it.lastSeenMs > 0L && (nowTs - it.lastSeenMs) <= 86_400_000L }
    val active7d = devices.count { it.lastSeenMs > 0L && (nowTs - it.lastSeenMs) <= 7L * 86_400_000L }
    val outdated = devices.count { it.appVersionCode < latestBuildCode }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        AdminStatCard("Online Now", "$onlineNow", if (onlineNow > 0) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.amber, Modifier.weight(1f))
        AdminStatCard("Total Devices", "$total", wp.accent, Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        AdminStatCard("Active 24h", "$active24h", wp.accent, Modifier.weight(1f))
        AdminStatCard("Active 7 Days", "$active7d", (if (wp.isDark) Wa.Green else Wa.GreenDark), Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        AdminStatCard("Outdated Builds", "$outdated", if (outdated > 0) wp.amber else wp.muted, Modifier.weight(1f))
        AdminStatCard("Blocked / Admins", "$blockedCount / $coAdminCount", if (blockedCount > 0) wp.danger else Color(0xFFBA68C8), Modifier.weight(1f))
    }

    // ---- This Phone · Always-Online Keep-Alive Diagnostics ----
    AdminPanelCard(title = "This Phone · Always-Online") {
        StatusPillRow("Presence Service", if (presenceActive) "RUNNING" else "STOPPED", presenceActive, warn = !presenceActive)
        StatusPillRow("Battery Unrestricted", if (keepAliveStatus.batteryUnrestricted) "ALLOWED" else "ACTION NEEDED", keepAliveStatus.batteryUnrestricted, warn = !keepAliveStatus.batteryUnrestricted)
        StatusPillRow("Exact Alarms", if (keepAliveStatus.exactAlarmsAllowed) "ALLOWED" else "ACTION NEEDED", keepAliveStatus.exactAlarmsAllowed, warn = !keepAliveStatus.exactAlarmsAllowed)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MiniActionButton(
                text = if (pingingOnline) "Pinging…" else "Ping Online Now",
                tint = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                enabled = !pingingOnline,
                onClick = onPingOnlineNow,
            )
            if (!keepAliveStatus.batteryUnrestricted) {
                MiniActionButton(
                    text = "Allow Battery",
                    tint = wp.amber,
                    enabled = true,
                    onClick = onOpenBattery,
                )
            }
            if (!keepAliveStatus.exactAlarmsAllowed) {
                MiniActionButton(
                    text = "Allow Alarms",
                    tint = wp.amber,
                    enabled = true,
                    onClick = onOpenExactAlarms,
                )
            }
        }
        if (keepAliveStatus.isXiaomiHyperOs || keepAliveStatus.hasOemBatteryScreen) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MiniActionButton(
                    text = "${keepAliveStatus.oemLabel} Battery",
                    tint = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                    enabled = true,
                    onClick = onOpenOemBattery,
                )
                MiniActionButton(
                    text = "Autostart",
                    tint = wp.accent,
                    enabled = true,
                    onClick = onOpenAutostart,
                )
            }
        }
    }

    // ---- Version Breakdown ----
    AdminPanelCard(title = "Version Breakdown") {
        if (devices.isEmpty()) {
            Text(
                text = "No device telemetry loaded yet.",
                color = wp.muted,
                fontSize = 12.sp,
            )
        } else {
            val denom = total.coerceAtLeast(1)
            val groups = devices
                .groupBy { "v${it.appVersionName} (Build ${it.appVersionCode})" to it.appVersionCode }
                .entries
                .sortedByDescending { it.key.second }
            val rawPercents = groups.map { it.value.size * 100.0 / denom }
            val floorPercents = rawPercents.map { it.toInt() }.toMutableList()
            val remainder = (100 - floorPercents.sum()).coerceAtLeast(0)
            if (remainder > 0 && groups.isNotEmpty()) {
                val order = rawPercents.indices.sortedByDescending { rawPercents[it] - floorPercents[it] }
                for (i in 0 until remainder.coerceAtMost(order.size)) {
                    floorPercents[order[i]] += 1
                }
            }

            groups.forEachIndexed { idx, (key, list) ->
                val ratio = (list.size.toFloat() / denom).coerceIn(0f, 1f)
                val pct = floorPercents.getOrElse(idx) { (ratio * 100f).roundToInt() }
                val isLatest = key.second >= latestBuildCode
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = key.first,
                            color = if (isLatest) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.ink,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${list.size} ($pct%)",
                            color = wp.muted,
                            fontSize = 12.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(wp.line.copy(alpha = 0.45f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(ratio.coerceIn(0.03f, 1f))
                                .height(7.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (isLatest) {
                                        Brush.horizontalGradient(listOf(GlassEmerald, GlassCyan))
                                    } else {
                                        Brush.horizontalGradient(listOf(GlassAmber, Color(0xFFF97316)))
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }

    // ---- Live App Controls Summary ----
    AdminPanelCard(title = "Live App Status") {
        StatusPillRow("Broadcast Banner", if (settings.broadcastEnabled) "ON" else "OFF", settings.broadcastEnabled)
        StatusPillRow("Maintenance Mode", if (settings.maintenanceEnabled) "ACTIVE" else "OFF", settings.maintenanceEnabled, warn = true)
        StatusPillRow(
            "Force Update",
            if (settings.minSupportedVersionCode > 0) "Min Build ${settings.minSupportedVersionCode}" else "OFF",
            settings.minSupportedVersionCode > 0,
            warn = true,
        )
        StatusPillRow("Audio Priority", if (settings.opusPriorityEnabled) "Opus 251 (48 kHz)" else "AAC 140", settings.opusPriorityEnabled)
        StatusPillRow("Invite Alerts", if (settings.inviteNotificationsEnabled) "ON" else "OFF", settings.inviteNotificationsEnabled)
        StatusPillRow(
            "Agora Voice",
            if (settings.cloudflareTurnEndpoint.isNotBlank() || AgoraTokenProvider.isConfigured()) "Configured" else "Needed",
            settings.cloudflareTurnEndpoint.isNotBlank() || AgoraTokenProvider.isConfigured(),
            warn = settings.cloudflareTurnEndpoint.isBlank() && !AgoraTokenProvider.isConfigured(),
        )
        StatusPillRow("Max Queue Size", "${settings.maxQueueSize} videos", true)
    }
}

@Composable
private fun AdminDevicesTab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    devicesState: InstalledDevicesState,
    adminState: AdminControlState,
    myUid: String,
    nowTs: Long,
    latestBuildCode: Int,
    blockedUids: Set<String>,
    coAdminUids: Set<String>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    activeFilter: DeviceFilter,
    onFilterChange: (DeviceFilter) -> Unit,
    onBlockClick: (InstalledDeviceInfo) -> Unit,
    onUnblockClick: (String) -> Unit,
    onMakeCoAdmin: (InstalledDeviceInfo) -> Unit,
    onRemoveCoAdmin: (String) -> Unit,
    onDeleteDevice: (InstalledDeviceInfo) -> Unit,
    liveTalkState: AdminLiveTalkState,
    onCallStatusClick: (InstalledDeviceInfo) -> Unit,
    onNetworkStatusClick: (InstalledDeviceInfo) -> Unit,
    onMicClick: (InstalledDeviceInfo) -> Unit,
    onCleanDuplicates: () -> Unit,
    liveTimerNowMs: Long = nowTs,
) {
    val context = LocalContext.current
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val greenInk = if (dark) GlassEmerald else Color(0xFF0E7A36)

    val filterCounts = remember(devicesState.devices, blockedUids, coAdminUids, latestBuildCode, nowTs) {
        mapOf(
            DeviceFilter.ALL to devicesState.devices.size,
            DeviceFilter.ONLINE to devicesState.devices.count {
                it.uid !in blockedUids && it.lastSeenMs > 0L && (nowTs - it.lastSeenMs) <= DeviceInstallTracker.ONLINE_WINDOW_MS
            },
            DeviceFilter.OFFLINE to devicesState.devices.count {
                it.uid !in blockedUids && (it.lastSeenMs <= 0L || (nowTs - it.lastSeenMs) > DeviceInstallTracker.ONLINE_WINDOW_MS)
            },
            DeviceFilter.LOW_BATTERY to devicesState.devices.count {
                it.batteryPercent in 0..20 && !it.isCharging
            },
            DeviceFilter.ACTIVE_24H to devicesState.devices.count { it.lastSeenMs > 0L && (nowTs - it.lastSeenMs) <= 86_400_000L },
            DeviceFilter.OUTDATED to devicesState.devices.count { it.appVersionCode < latestBuildCode },
            DeviceFilter.BLOCKED to devicesState.devices.count { it.uid in blockedUids },
            DeviceFilter.ADMINS to devicesState.devices.count { it.email.lowercase() == "mrfaridop@gmail.com" || it.uid in coAdminUids },
        )
    }

    val query = searchQuery.trim().lowercase()
    val filtered = remember(devicesState.devices, query, activeFilter, blockedUids, coAdminUids, latestBuildCode, nowTs) {
        devicesState.devices.filter { dev ->
            val matchesQuery = query.isBlank() ||
                dev.displayName.lowercase().contains(query) ||
                dev.email.lowercase().contains(query) ||
                dev.deviceModel.lowercase().contains(query) ||
                dev.appVersionName.lowercase().contains(query)
            val matchesFilter = when (activeFilter) {
                DeviceFilter.ALL -> true
                DeviceFilter.ONLINE -> dev.uid !in blockedUids && dev.lastSeenMs > 0L && (nowTs - dev.lastSeenMs) <= DeviceInstallTracker.ONLINE_WINDOW_MS
                DeviceFilter.OFFLINE -> dev.uid !in blockedUids && (dev.lastSeenMs <= 0L || (nowTs - dev.lastSeenMs) > DeviceInstallTracker.ONLINE_WINDOW_MS)
                DeviceFilter.LOW_BATTERY -> dev.batteryPercent in 0..20 && !dev.isCharging
                DeviceFilter.ACTIVE_24H -> dev.lastSeenMs > 0L && (nowTs - dev.lastSeenMs) <= 86_400_000L
                DeviceFilter.OUTDATED -> dev.appVersionCode < latestBuildCode
                DeviceFilter.BLOCKED -> dev.uid in blockedUids
                DeviceFilter.ADMINS -> dev.email.lowercase() == "mrfaridop@gmail.com" || dev.uid in coAdminUids
            }
            matchesQuery && matchesFilter
        }
    }

    val duplicateCount = remember(devicesState.devices) {
        val uniqueGroups = devicesState.devices
            .map { "${it.uid.lowercase()}|${it.deviceModel.lowercase()}" }
            .toSet()
            .size
        (devicesState.devices.size - uniqueGroups).coerceAtLeast(0)
    }

    val deviceUids = remember(devicesState.devices) { devicesState.devices.map { it.uid }.toSet() }
    val orphanBlocked = remember(adminState.blockedUsers, deviceUids) {
        adminState.blockedUsers.filter { it.uid !in deviceUids }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "dev_search") {
            WaTextField(
                value = searchQuery,
                onValueChange = { onSearchChange(it.take(80)) },
                placeholder = "Search name, Gmail, phone model…",
                dark = dark,
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp,
            )
        }

        item(key = "dev_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                DeviceFilter.entries.forEach { f ->
                    val selected = activeFilter == f
                    val cnt = filterCounts[f] ?: 0
                    val chipShape = RoundedCornerShape(999.dp)
                    Box(
                        modifier = Modifier
                            .then(
                                if (selected) {
                                    Modifier
                                        .clip(chipShape)
                                        .background(GlassAccentBrush)
                                        .border(1.dp, Color(0x4DFFFFFF), chipShape)
                                } else {
                                    Modifier.glassSurface(chipShape)
                                },
                            )
                            .hyperClickable(onClick = { onFilterChange(f) })
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = "${f.label} ($cnt)",
                            color = if (selected) Color.White else wp.muted,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        devicesState.error?.let { err ->
            item(key = "dev_err") {
                Text(text = err, color = wp.danger, fontSize = 12.sp)
            }
        }

        item(key = "dev_count_bar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val capSuffix = if (devicesState.devices.size >= DeviceInstallTracker.MAX_ADMIN_LIST_LIMIT.toInt()) {
                    " · latest 100 max"
                } else {
                    ""
                }
                Text(
                    text = "Showing ${filtered.size} of ${devicesState.devices.size} device(s)$capSuffix",
                    color = wp.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                if (duplicateCount > 0) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(wp.amber.copy(alpha = 0.16f))
                            .border(1.dp, wp.amber.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .clickable(onClick = onCleanDuplicates)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "Clean $duplicateCount duplicate${if (duplicateCount > 1) "s" else ""}",
                            color = wp.amber,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item(key = "dev_empty") {
                AdminPanelCard(title = "No matching devices") {
                    Text(
                        text = "Try adjusting your filter or search query.",
                        color = wp.muted,
                        fontSize = 12.sp,
                    )
                }
            }
        } else {
            items(items = filtered, key = { it.installId }) { dev ->
                val isOnline = dev.uid !in blockedUids && dev.lastSeenMs > 0L && (nowTs - dev.lastSeenMs) <= DeviceInstallTracker.ONLINE_WINDOW_MS
                val isRecent = dev.lastSeenMs > 0L && (nowTs - dev.lastSeenMs) <= 86_400_000L
                val isBlocked = dev.uid in blockedUids
                val isOwnerEmail = dev.email.lowercase() == "mrfaridop@gmail.com"
                val isCoAdmin = dev.uid in coAdminUids
                val isSelf = dev.uid == myUid
                val isLatest = dev.appVersionCode >= latestBuildCode
                val busy = adminState.actionBusyUid == dev.uid

                val cardAccent = when {
                    isBlocked -> wp.danger
                    isOwnerEmail -> wp.accent
                    isCoAdmin -> GlassPurple
                    else -> null
                }
                val statusDotColor = when {
                    isBlocked -> wp.danger
                    isOnline -> greenInk
                    isRecent -> wp.amber
                    else -> wp.muted.copy(alpha = 0.5f)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassSurface(RoundedCornerShape(24.dp), accentBorder = cardAccent)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.size(40.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(avatarGradientFor(dev.uid, isOwnerEmail, isBlocked))
                                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = deviceInitials(dev.displayName),
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor)
                                    .border(2.dp, wp.bg, CircleShape),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = dev.displayName,
                                    color = wp.ink,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isOnline) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(greenInk.copy(alpha = 0.18f))
                                            .border(1.dp, greenInk.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "Online",
                                            color = greenInk,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                            val seenLabel = if (isOnline) "Just now" else formatAdminRelativeSeen(dev.lastSeenMs, nowTs)
                            Text(
                                text = "${dev.email} · $seenLabel",
                                color = wp.muted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "v${dev.appVersionName}",
                            color = if (isLatest) greenInk else wp.amber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable { onDeleteDevice(dev) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove record",
                                tint = wp.muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${formatCleanDeviceModel(dev.deviceModel)} · ${dev.androidVersion}",
                            color = wp.ink.copy(alpha = 0.9f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (dev.batteryPercent in 0..100 || dev.bluetoothBatteryPercent in 0..100) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (dev.batteryPercent in 0..100) {
                                    val batColor = when {
                                        dev.isCharging -> wp.accent
                                        dev.batteryPercent <= 20 -> wp.danger
                                        dev.batteryPercent <= 49 -> wp.amber
                                        else -> greenInk
                                    }
                                    val fillFrac = (dev.batteryPercent / 100f).coerceIn(0.08f, 1f)
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(batColor.copy(alpha = 0.16f))
                                            .border(1.dp, batColor.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                modifier = Modifier
                                                    .size(width = 16.dp, height = 9.dp)
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .border(1.dp, batColor, RoundedCornerShape(2.dp))
                                                    .padding(1.5.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth(fillFrac)
                                                        .height(6.dp)
                                                        .clip(RoundedCornerShape(1.dp))
                                                        .background(batColor),
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(width = 2.dp, height = 4.dp)
                                                    .clip(RoundedCornerShape(topEnd = 1.dp, bottomEnd = 1.dp))
                                                    .background(batColor),
                                            )
                                        }
                                        Text(
                                            text = if (dev.isCharging) "⚡ ${dev.batteryPercent}%" else "${dev.batteryPercent}%",
                                            color = batColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (dev.bluetoothBatteryPercent in 0..100) {
                                    val btColor = when {
                                        dev.bluetoothBatteryPercent <= 20 -> wp.danger
                                        dev.bluetoothBatteryPercent <= 49 -> wp.amber
                                        else -> wp.accent
                                    }
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(btColor.copy(alpha = 0.16f))
                                            .border(1.dp, btColor.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                            .clickable {
                                                val label = dev.bluetoothName.ifBlank { "Bluetooth Device" }
                                                Toast.makeText(
                                                    context,
                                                    "$label · ${dev.bluetoothBatteryPercent}%",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                            .padding(horizontal = 7.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        BluetoothVectorIcon(
                                            color = btColor,
                                            modifier = Modifier.size(11.dp),
                                        )
                                        Text(
                                            text = "${dev.bluetoothBatteryPercent}%",
                                            color = btColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!isOwnerEmail && (isCoAdmin || isBlocked)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isCoAdmin) MiniBadge("Co-Admin", Color(0xFFBA68C8))
                            if (isBlocked) MiniBadge("Blocked", wp.danger)
                        }
                    }

                    if (dev.networkMode.isNotBlank()) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MiniNetworkStatusBadge(
                                mode = dev.networkMode,
                                name = dev.networkName,
                                type = dev.networkType,
                                bars = dev.networkBars,
                                roaming = dev.networkRoaming,
                                onClick = { onNetworkStatusClick(dev) },
                            )
                            if (dev.networkRoaming) {
                                MiniBadge("Roaming", wp.amber)
                            }
                        }
                    }

                    if (isOwnerEmail || !isSelf) {
                        val isTalkingWithDev = liveTalkState.active && liveTalkState.peerUid == dev.uid
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (isOwnerEmail || !isSelf) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (isOwnerEmail) {
                                        MiniBadge("Primary Owner", greenInk)
                                    }
                                    if (!isSelf) {
                                        MiniCallStatusBadge(
                                            callStatus = dev.callStatus,
                                            sinceMs = dev.callStatusSinceMs,
                                            nowMs = liveTimerNowMs,
                                            onClick = { onCallStatusClick(dev) },
                                        )
                                        MiniCameraStatusBadge(
                                            cameraStatus = dev.cameraStatus,
                                            sinceMs = dev.cameraStatusSinceMs,
                                            nowMs = liveTimerNowMs,
                                            onClick = { onCallStatusClick(dev) },
                                        )
                                        MiniScreenStatusBadge(
                                            screenState = dev.screenState,
                                            sinceMs = dev.screenStateSinceMs,
                                            nowMs = liveTimerNowMs,
                                            onClick = { onCallStatusClick(dev) },
                                        )
                                    }
                                }
                            }
                            if (!isSelf) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    MiniMicButton(
                                        active = isTalkingWithDev,
                                        enabled = !busy,
                                        onClick = { onMicClick(dev) },
                                    )
                                    if (!isOwnerEmail) {
                                        MiniActionButton(
                                            text = if (busy) "…" else if (isBlocked) "Unblock" else "Block",
                                            tint = if (isBlocked) greenInk else wp.danger,
                                            enabled = !busy,
                                            onClick = {
                                                if (isBlocked) onUnblockClick(dev.uid) else onBlockClick(dev)
                                            },
                                        )
                                        if (adminState.isPrimaryAdmin) {
                                            MiniActionButton(
                                                text = if (isCoAdmin) "Remove Admin" else "Make Admin",
                                                tint = Color(0xFFBA68C8),
                                                enabled = !busy,
                                                onClick = {
                                                    if (isCoAdmin) onRemoveCoAdmin(dev.uid) else onMakeCoAdmin(dev)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (orphanBlocked.isNotEmpty() && (activeFilter == DeviceFilter.ALL || activeFilter == DeviceFilter.BLOCKED)) {
            item(key = "dev_orphan_blocked") {
                AdminPanelCard(title = "Other Blocked Accounts (${orphanBlocked.size})") {
                    orphanBlocked.forEach { b ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(b.displayName, color = wp.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text("${b.email} · ${b.reason}", color = wp.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            MiniActionButton(
                                text = "Unblock",
                                tint = greenInk,
                                enabled = adminState.actionBusyUid != b.uid,
                                onClick = { onUnblockClick(b.uid) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminControlsTab(
    currentSettings: AdminRemoteSettings,
    saving: Boolean,
    currentBuildCode: Int,
    onSave: (AdminRemoteSettings, Boolean) -> Unit,
) {
    var controlsDirty by remember { mutableStateOf(false) }
    var syncedSettingsSnapshot by remember { mutableStateOf(currentSettings) }
    var broadcastOn by remember { mutableStateOf(currentSettings.broadcastEnabled) }
    var broadcastTitle by remember { mutableStateOf(currentSettings.broadcastTitle) }
    var broadcastMsg by remember { mutableStateOf(currentSettings.broadcastMessage) }
    var maintenanceOn by remember { mutableStateOf(currentSettings.maintenanceEnabled) }
    var maintenanceMsg by remember {
        mutableStateOf(currentSettings.maintenanceMessage.ifBlank { "Watch Party is currently under maintenance. Please check back shortly." })
    }
    var forceUpdateOn by remember { mutableStateOf(currentSettings.minSupportedVersionCode > 0) }
    var minBuildText by remember {
        mutableStateOf(
            if (currentSettings.minSupportedVersionCode > 0) {
                currentSettings.minSupportedVersionCode.toString()
            } else {
                currentBuildCode.toString()
            },
        )
    }
    var opusOn by remember { mutableStateOf(currentSettings.opusPriorityEnabled) }
    var invitesOn by remember { mutableStateOf(currentSettings.inviteNotificationsEnabled) }
    var maxQueue by remember { mutableIntStateOf(currentSettings.maxQueueSize.coerceIn(5, 50)) }
    var turnEndpoint by remember { mutableStateOf(currentSettings.cloudflareTurnEndpoint) }
    var testingAgora by remember { mutableStateOf(false) }
    var agoraTestResult by remember { mutableStateOf<AgoraTokenProvider.AgoraTestResult?>(null) }
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(currentSettings) {
        if (!controlsDirty && currentSettings != syncedSettingsSnapshot) {
            syncedSettingsSnapshot = currentSettings
            broadcastOn = currentSettings.broadcastEnabled
            broadcastTitle = currentSettings.broadcastTitle
            broadcastMsg = currentSettings.broadcastMessage
            maintenanceOn = currentSettings.maintenanceEnabled
            maintenanceMsg = currentSettings.maintenanceMessage.ifBlank { "Watch Party is currently under maintenance. Please check back shortly." }
            forceUpdateOn = currentSettings.minSupportedVersionCode > 0
            minBuildText = if (currentSettings.minSupportedVersionCode > 0) {
                currentSettings.minSupportedVersionCode.toString()
            } else {
                currentBuildCode.toString()
            }
            opusOn = currentSettings.opusPriorityEnabled
            invitesOn = currentSettings.inviteNotificationsEnabled
            maxQueue = currentSettings.maxQueueSize.coerceIn(5, 50)
            turnEndpoint = currentSettings.cloudflareTurnEndpoint
        }
    }

    // ---- 1) Broadcast Banner ----
    AdminPanelCard(title = "Global Broadcast Banner") {
        AdminToggleRow(
            title = "Show banner on Home screen",
            subtitle = "Displays an announcement banner to all users on the Home screen",
            checked = broadcastOn,
            onCheckedChange = { broadcastOn = it; controlsDirty = true },
        )
        WaTextField(
            value = broadcastTitle,
            onValueChange = { broadcastTitle = it.take(80); controlsDirty = true },
            placeholder = "Title (e.g. New Update Live)",
            dark = dark,
            modifier = Modifier.fillMaxWidth(),
            height = 44.dp,
        )
        WaTextField(
            value = broadcastMsg,
            onValueChange = { broadcastMsg = it.take(400); controlsDirty = true },
            placeholder = "Write your announcement message…",
            dark = dark,
            modifier = Modifier.fillMaxWidth(),
            singleLine = false,
            maxLines = 4,
            minHeight = 76.dp,
        )
    }

    // ---- 2) Maintenance Mode ----
    AdminPanelCard(title = "Maintenance Mode") {
        AdminToggleRow(
            title = "Pause app for regular users",
            subtitle = "Admins can bypass; regular users will see the maintenance notice",
            checked = maintenanceOn,
            onCheckedChange = { maintenanceOn = it; controlsDirty = true },
        )
        WaTextField(
            value = maintenanceMsg,
            onValueChange = { maintenanceMsg = it.take(300); controlsDirty = true },
            placeholder = "Maintenance message…",
            dark = dark,
            modifier = Modifier.fillMaxWidth(),
            singleLine = false,
            maxLines = 4,
            minHeight = 68.dp,
        )
    }

    // ---- 3) Force Update ----
    AdminPanelCard(title = "Force Update Gate") {
        AdminToggleRow(
            title = "Require minimum build #",
            subtitle = "Users on older builds must update before continuing",
            checked = forceUpdateOn,
            onCheckedChange = {
                forceUpdateOn = it
                controlsDirty = true
                if (it && (minBuildText.toIntOrNull() ?: 0) <= 0) {
                    minBuildText = currentBuildCode.toString()
                }
            },
        )
        if (forceUpdateOn) {
            WaTextField(
                value = minBuildText,
                onValueChange = { minBuildText = it.filter { c -> c.isDigit() }.take(7); controlsDirty = true },
                placeholder = "Min Build # (e.g. $currentBuildCode)",
                dark = dark,
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            val parsedPreview = minBuildText.toIntOrNull() ?: 0
            if (parsedPreview > currentBuildCode) {
                Text(
                    text = "Note: Build $parsedPreview is newer than your current Build $currentBuildCode — publish the APK first so regular users aren't stuck.",
                    color = wp.amber,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
    }

    // ---- 4) Remote Feature Flags ----
    AdminPanelCard(title = "Remote Feature Flags") {
        AdminToggleRow(
            title = "Opus High (48 kHz) Audio Priority",
            subtitle = "ON: Opus 251 first · OFF: AAC 140 first",
            checked = opusOn,
            onCheckedChange = { opusOn = it; controlsDirty = true },
        )
        HorizontalDivider(color = wp.line)
        AdminToggleRow(
            title = "Room Join Invite Notifications",
            subtitle = "Send a live alert when a friend taps Join on a room",
            checked = invitesOn,
            onCheckedChange = { invitesOn = it; controlsDirty = true },
        )
        HorizontalDivider(color = wp.line)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Max Shared Queue Size: $maxQueue videos",
                color = wp.ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 50).forEach { cap ->
                    val chosen = maxQueue == cap
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .then(
                                if (chosen) {
                                    Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(wp.accent)
                                        .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(10.dp))
                                } else {
                                    Modifier.glassSurface(RoundedCornerShape(10.dp))
                                },
                            )
                            .hyperClickable(onClick = { maxQueue = cap; controlsDirty = true }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "$cap videos",
                            color = if (chosen) wp.accent.onAccentInk() else wp.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }

    // ---- 5) Voice Engine: Agora HD Voice (APAC/India · 10,000 mins/mo Free) ----
    AdminPanelCard(title = "Voice Engine · Agora HD Voice") {
        val workerReady = AgoraTokenProvider.isConfigured()
        val edgeColo = AgoraTokenProvider.lastEdgeLabel
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniBadge("Agora HD", wp.accent)
            MiniBadge(
                text = when {
                    workerReady && edgeColo.isNotBlank() -> "Worker · Edge $edgeColo"
                    workerReady -> "Token Worker Live"
                    else -> "Worker URL Needed"
                },
                color = if (workerReady) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.amber,
            )
        }
        Text(
            text = "Cloudflare Worker generates ephemeral Agora 007 tokens server-side (keeps AGORA_APP_CERTIFICATE secret). 10,000 free mins/month included.",
            color = wp.muted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
        WaTextField(
            value = turnEndpoint,
            onValueChange = {
                turnEndpoint = it.take(256)
                agoraTestResult = null
                controlsDirty = true
            },
            placeholder = "https://watchparty-agora.yourname.workers.dev",
            dark = dark,
            modifier = Modifier.fillMaxWidth(),
            singleLine = false,
            maxLines = 3,
            minHeight = 52.dp,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .glassSurface(RoundedCornerShape(10.dp), accentBorder = wp.accent)
                    .hyperClickable(
                        enabled = !testingAgora,
                        onClick = {
                            testingAgora = true
                            agoraTestResult = null
                            scope.launch {
                                val res = AgoraTokenProvider.testEndpoint(turnEndpoint)
                                agoraTestResult = res
                                testingAgora = false
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (testingAgora) "Testing…" else "Test Agora",
                    color = wp.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .glassSurface(RoundedCornerShape(10.dp))
                    .hyperClickable(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(
                                ClipData.newPlainText(
                                    "Watch Party Agora Worker",
                                    AgoraTokenProvider.WORKER_JS_TEMPLATE,
                                ),
                            )
                            Toast.makeText(context, "Agora Worker code copied!", Toast.LENGTH_SHORT).show()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Copy Worker Code",
                    color = wp.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        agoraTestResult?.let { res ->
            Text(
                text = res.summary,
                color = when {
                    res.ok -> (if (wp.isDark) Wa.Green else Wa.GreenDark)
                    !res.configured -> wp.amber
                    else -> wp.danger
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    GradientButton(
        text = if (saving) "Saving Controls…" else "Save All Controls Live",
        enabled = !saving,
        dark = dark,
        onClick = {
            val broadcastChanged = broadcastOn && (
                !currentSettings.broadcastEnabled ||
                    broadcastTitle.trim() != currentSettings.broadcastTitle ||
                    broadcastMsg.trim() != currentSettings.broadcastMessage
                )
            val parsedMinBuild = if (forceUpdateOn) {
                (minBuildText.toIntOrNull() ?: currentBuildCode).coerceIn(1, 1_000_000)
            } else {
                0
            }
            val draft = AdminRemoteSettings(
                broadcastEnabled = broadcastOn,
                broadcastId = currentSettings.broadcastId,
                broadcastTitle = broadcastTitle,
                broadcastMessage = broadcastMsg,
                maintenanceEnabled = maintenanceOn,
                maintenanceMessage = maintenanceMsg,
                minSupportedVersionCode = parsedMinBuild,
                opusPriorityEnabled = opusOn,
                inviteNotificationsEnabled = invitesOn,
                maxQueueSize = maxQueue,
                cloudflareTurnEndpoint = turnEndpoint.trim(),
            )
            controlsDirty = false
            onSave(draft, broadcastChanged)
        },
        modifier = Modifier.fillMaxWidth(),
        height = 46.dp,
    )
}

@Composable
private fun AdminUpdatesTab(
    state: AppUpdateState,
    onPublish: (Int, String, String, String, String) -> Unit,
) {
    val release = state.latestRelease
    val useCurrentBuild = (release?.versionCode ?: 0) < state.currentVersionCode
    val prefillBuild = if (useCurrentBuild) {
        state.currentVersionCode
    } else {
        release?.versionCode ?: state.currentVersionCode
    }
    val prefillVer = if (useCurrentBuild) {
        state.currentVersionName
    } else {
        release?.versionName?.ifBlank { state.currentVersionName } ?: state.currentVersionName
    }
    val prefillApkUrl = release?.apkUrl?.ifBlank { state.defaultApkUrl } ?: state.defaultApkUrl
    val prefillPageUrl = release?.downloadPageUrl?.ifBlank { state.defaultDownloadPageUrl } ?: state.defaultDownloadPageUrl
    val prefillNotes = release?.releaseNotes?.ifBlank { state.defaultReleaseNotes } ?: state.defaultReleaseNotes

    var updatesDirty by remember { mutableStateOf(false) }
    var syncedReleaseKey by remember {
        mutableStateOf("$prefillBuild|$prefillVer|$prefillApkUrl|$prefillPageUrl|$prefillNotes")
    }
    var draftBuild by remember { mutableStateOf(prefillBuild.toString()) }
    var draftVer by remember { mutableStateOf(prefillVer) }
    var draftApkUrl by remember { mutableStateOf(prefillApkUrl) }
    var draftPageUrl by remember { mutableStateOf(prefillPageUrl) }
    var draftNotes by remember { mutableStateOf(prefillNotes) }

    val wp = LocalWpColors.current
    val dark = wp.isDark
    val incomingKey = "$prefillBuild|$prefillVer|$prefillApkUrl|$prefillPageUrl|$prefillNotes"
    LaunchedEffect(incomingKey) {
        if (!updatesDirty && incomingKey != syncedReleaseKey) {
            syncedReleaseKey = incomingKey
            draftBuild = prefillBuild.toString()
            draftVer = prefillVer
            draftApkUrl = prefillApkUrl
            draftPageUrl = prefillPageUrl
            draftNotes = prefillNotes
        }
    }

    AdminPanelCard(title = "Publish APK Update to All Users") {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Current phone build: v${state.currentVersionName} (Build ${state.currentVersionCode})",
                color = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (release != null) {
                Text(
                    text = "Live published: v${release.versionName} (Build ${release.versionCode})",
                    color = wp.muted,
                    fontSize = 11.sp,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AdminFieldLabel("Version Name")
                WaTextField(
                    value = draftVer,
                    onValueChange = { draftVer = it.take(32); updatesDirty = true },
                    placeholder = "1.0.0",
                    dark = dark,
                    modifier = Modifier.fillMaxWidth(),
                    height = 44.dp,
                )
            }
            Column(modifier = Modifier.width(104.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AdminFieldLabel("Build #")
                WaTextField(
                    value = draftBuild,
                    onValueChange = { draftBuild = it.filter { c -> c.isDigit() }.take(7); updatesDirty = true },
                    placeholder = "Build #",
                    dark = dark,
                    modifier = Modifier.fillMaxWidth(),
                    height = 44.dp,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AdminFieldLabel("Direct APK URL")
            WaTextField(
                value = draftApkUrl,
                onValueChange = { draftApkUrl = it.take(512); updatesDirty = true },
                placeholder = "https://.../WatchParty.apk",
                dark = dark,
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                maxLines = 3,
                minHeight = 52.dp,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AdminFieldLabel("Download Page URL (optional)")
            WaTextField(
                value = draftPageUrl,
                onValueChange = { draftPageUrl = it.take(512); updatesDirty = true },
                placeholder = "Download page URL (optional)",
                dark = dark,
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                maxLines = 3,
                minHeight = 52.dp,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AdminFieldLabel("Release Notes")
            WaTextField(
                value = draftNotes,
                onValueChange = { draftNotes = it.take(600); updatesDirty = true },
                placeholder = "Release notes…",
                dark = dark,
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                maxLines = 5,
                minHeight = 84.dp,
            )
        }
        state.error?.takeIf { it.isNotBlank() }?.let { err ->
            Text(
                text = err,
                color = wp.danger,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 16.sp,
            )
        }
        state.statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
            Text(
                text = msg,
                color = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 16.sp,
            )
        }
        GradientButton(
            text = if (state.publishing) "Publishing…" else "Publish Update Now",
            enabled = !state.publishing,
            dark = dark,
            onClick = {
                updatesDirty = false
                onPublish(
                    draftBuild.toIntOrNull() ?: 0,
                    draftVer,
                    draftApkUrl,
                    draftPageUrl,
                    draftNotes,
                )
            },
            modifier = Modifier.fillMaxWidth(),
            height = 44.dp,
        )
    }

    val ctx = LocalContext.current
    var showCrashConfirm by remember { mutableStateOf(false) }

    AdminPanelCard(title = "Firebase Crashlytics") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (CrashReporter.isReady()) "SDK Active · Auto-reporting enabled" else "SDK Initializing",
                color = if (CrashReporter.isReady()) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.amber,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "v${state.currentVersionName}",
                color = wp.muted,
                fontSize = 11.5.sp,
            )
        }
        Text(
            text = "Send a test crash and reopen the app to verify your Firebase Crashlytics dashboard.",
            color = wp.muted,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .glassSurface(RoundedCornerShape(10.dp), accentBorder = wp.accent)
                    .hyperClickable(
                        onClick = {
                            val ok = CrashReporter.sendTestNonFatal()
                            Toast.makeText(
                                ctx,
                                if (ok) "Test non-fatal report sent to Crashlytics." else "Crashlytics is not ready yet.",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Send Non-Fatal",
                    color = wp.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(wp.danger.copy(alpha = 0.14f))
                    .border(1.dp, wp.danger.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .hyperClickable(onClick = { showCrashConfirm = true }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Force Test Crash",
                    color = wp.danger,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }

    if (showCrashConfirm) {
        AlertDialog(
            onDismissRequest = { showCrashConfirm = false },
            shape = RoundedCornerShape(28.dp),
            containerColor = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = { Text("Force Test Crash?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "This will intentionally crash the app to test Firebase Crashlytics reporting. Reopen the app afterward to upload the report.",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCrashConfirm = false
                        CrashReporter.triggerTestCrash()
                    },
                ) {
                    Text("Crash Now", color = wp.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCrashConfirm = false }) {
                    Text("Cancel", color = wp.muted)
                }
            },
        )
    }
}

@Composable
private fun AdminStatCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val numericValue = value.trim().toIntOrNull()
    Column(
        modifier = modifier
            .glassSurface(RoundedCornerShape(22.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (numericValue != null) {
            AnimatedCounterText(
                count = numericValue,
                color = accent,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
            )
        } else {
            Text(
                text = value,
                color = accent,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Text(
            text = label,
            color = wp.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun AdminPanelCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val wp = LocalWpColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassSurface(RoundedCornerShape(24.dp))
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            color = wp.ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
        content()
    }
}

@Composable
private fun StatusPillRow(
    label: String,
    value: String,
    active: Boolean,
    warn: Boolean = false,
) {
    val wp = LocalWpColors.current
    val pillColor = when {
        active && warn -> wp.amber
        active -> (if (wp.isDark) Wa.Green else Wa.GreenDark)
        else -> wp.muted
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, color = wp.muted, fontSize = 12.sp)
        Text(
            text = value,
            color = pillColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun AdminFieldLabel(text: String) {
    Text(
        text = text,
        color = LocalWpColors.current.muted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun AdminToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val wp = LocalWpColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = wp.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, color = wp.muted, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = wp.accent,
                checkedBorderColor = wp.accent,
                uncheckedThumbColor = wp.muted,
                uncheckedTrackColor = wp.line.copy(alpha = 0.72f),
                uncheckedBorderColor = wp.muted.copy(alpha = 0.45f),
            ),
        )
    }
}

@Composable
private fun MiniBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.18f))
            .border(1.dp, color.copy(alpha = 0.38f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MiniActionButton(
    text: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = 0.17f))
            .border(1.dp, tint.copy(alpha = 0.42f), RoundedCornerShape(999.dp))
            .hyperClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.5.dp),
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MiniMicButton(
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (active) GlassEmerald else GlassCyan
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = if (active) 0.25f else 0.17f))
            .border(1.dp, tint.copy(alpha = if (active) 0.72f else 0.46f), RoundedCornerShape(999.dp))
            .hyperClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MicVectorIcon(
            color = tint,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = if (active) "Live" else "Mic",
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun formatLiveStatusDuration(sinceMs: Long, nowMs: Long): String {
    if (sinceMs <= 0L) return ""
    val totalSec = ((nowMs - sinceMs) / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return when {
        hrs > 0L -> "${hrs}h ${mins}min ${secs}s"
        mins > 0L -> "${mins}min ${secs}s"
        else -> "${secs}s"
    }
}

@Composable
private fun MiniCallStatusBadge(
    callStatus: String,
    sinceMs: Long = 0L,
    nowMs: Long = 0L,
    onClick: () -> Unit = {},
) {
    if (callStatus != "sim" && callStatus != "voip" && callStatus != "idle") return
    val tint = when (callStatus) {
        "sim" -> Color(0xFFFF6B6B)
        "voip" -> Color(0xFFFFB74D)
        else -> Color(0xFF25D366)
    }
    val baseLabel = when (callStatus) {
        "sim" -> "On Call"
        "voip" -> "Busy"
        else -> "Free"
    }
    val dur = if (callStatus == "sim" || callStatus == "voip") formatLiveStatusDuration(sinceMs, nowMs) else ""
    val label = if (dur.isNotEmpty()) "$baseLabel · $dur" else baseLabel
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = if (callStatus == "idle") 0.14f else 0.20f))
            .border(1.dp, tint.copy(alpha = if (callStatus == "idle") 0.36f else 0.55f), RoundedCornerShape(999.dp))
            .hyperClickable(enabled = true, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Call,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CameraStatusVectorIcon(
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.11f).coerceAtLeast(1.6f)
        // Camera body
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.08f, h * 0.24f),
            size = Size(w * 0.56f, h * 0.52f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = Stroke(width = strokeW),
        )
        // Side lens cone
        val cone = Path().apply {
            moveTo(w * 0.66f, h * 0.38f)
            lineTo(w * 0.92f, h * 0.24f)
            lineTo(w * 0.92f, h * 0.76f)
            lineTo(w * 0.66f, h * 0.62f)
            close()
        }
        drawPath(
            path = cone,
            color = color,
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )
        if (!active) {
            drawLine(
                color = color,
                start = Offset(w * 0.14f, h * 0.86f),
                end = Offset(w * 0.86f, h * 0.14f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun MiniCameraStatusBadge(
    cameraStatus: String,
    sinceMs: Long = 0L,
    nowMs: Long = 0L,
    onClick: () -> Unit = {},
) {
    if (cameraStatus != "on" && cameraStatus != "off") return
    val active = cameraStatus == "on"
    val tint = if (active) Color(0xFFFF6B6B) else Color(0xFF94A3B8)
    val dur = if (active) formatLiveStatusDuration(sinceMs, nowMs) else ""
    val label = when {
        active && dur.isNotEmpty() -> "Cam On · $dur"
        active -> "Cam On"
        else -> "Cam Off"
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = if (active) 0.20f else 0.12f))
            .border(1.dp, tint.copy(alpha = if (active) 0.55f else 0.34f), RoundedCornerShape(999.dp))
            .hyperClickable(enabled = true, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CameraStatusVectorIcon(
            active = active,
            color = tint,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun ScreenStatusVectorIcon(
    state: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (size.minDimension * 0.13f).coerceAtLeast(1.2f)
        if (state == "locked") {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.18f, h * 0.44f),
                size = androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.46f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.12f, w * 0.12f),
                style = Stroke(width = strokeW),
            )
            drawArc(
                color = color,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(w * 0.28f, h * 0.12f),
                size = androidx.compose.ui.geometry.Size(w * 0.44f, h * 0.56f),
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
        } else {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.22f, h * 0.08f),
                size = androidx.compose.ui.geometry.Size(w * 0.56f, h * 0.84f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.12f, w * 0.12f),
                style = Stroke(width = strokeW),
            )
            if (state == "on") {
                drawCircle(
                    color = color,
                    radius = (size.minDimension * 0.07f).coerceAtLeast(0.8f),
                    center = Offset(w * 0.50f, h * 0.77f),
                )
            } else {
                drawLine(
                    color = color,
                    start = Offset(w * 0.12f, h * 0.88f),
                    end = Offset(w * 0.88f, h * 0.12f),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun MiniScreenStatusBadge(
    screenState: String,
    sinceMs: Long = 0L,
    nowMs: Long = 0L,
    onClick: () -> Unit = {},
) {
    if (screenState != "on" && screenState != "locked" && screenState != "off") return
    val tint = when (screenState) {
        "on" -> Color(0xFF4ADE80)
        "locked" -> Color(0xFFFBBF24)
        else -> Color(0xFF94A3B8)
    }
    val baseLabel = when (screenState) {
        "on" -> "Screen On"
        "locked" -> "Locked"
        else -> "Screen Off"
    }
    val dur = formatLiveStatusDuration(sinceMs, nowMs)
    val label = if (dur.isNotEmpty()) "$baseLabel · $dur" else baseLabel
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = if (screenState == "off") 0.12f else 0.18f))
            .border(1.dp, tint.copy(alpha = if (screenState == "off") 0.34f else 0.48f), RoundedCornerShape(999.dp))
            .hyperClickable(enabled = true, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ScreenStatusVectorIcon(
            state = screenState,
            color = tint,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun BluetoothVectorIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.13f).coerceAtLeast(1.2f)
        val top = Offset(w * 0.50f, h * 0.08f)
        val bottom = Offset(w * 0.50f, h * 0.92f)
        val rightTop = Offset(w * 0.80f, h * 0.30f)
        val rightBottom = Offset(w * 0.80f, h * 0.70f)
        val leftTop = Offset(w * 0.20f, h * 0.28f)
        val leftBottom = Offset(w * 0.20f, h * 0.72f)
        drawLine(color = color, start = top, end = bottom, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = color, start = top, end = rightTop, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = color, start = rightTop, end = leftBottom, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = color, start = bottom, end = rightBottom, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = color, start = rightBottom, end = leftTop, strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

private fun networkQualityLabel(bars: Int): String = when {
    bars >= 4 -> "Excellent"
    bars == 3 -> "Good"
    bars == 2 -> "Fair"
    bars in 0..1 -> "Weak"
    else -> "Active"
}

private fun resolveNetworkToneColor(
    mode: String,
    bars: Int,
    roaming: Boolean,
    greenInk: Color,
    wp: WpColors,
): Color = when {
    bars in 0..1 -> wp.danger
    bars == 2 || roaming -> wp.amber
    mode == "wifi" -> wp.accent
    else -> greenInk
}

@Composable
private fun SimCardVectorIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.12f).coerceAtLeast(1.4f)
        val outline = Path().apply {
            moveTo(w * 0.22f, h * 0.08f)
            lineTo(w * 0.62f, h * 0.08f)
            lineTo(w * 0.84f, h * 0.30f)
            lineTo(w * 0.84f, h * 0.90f)
            lineTo(w * 0.22f, h * 0.90f)
            close()
        }
        drawPath(path = outline, color = color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.35f, h * 0.44f),
            size = Size(w * 0.36f, h * 0.30f),
            cornerRadius = CornerRadius(w * 0.06f, w * 0.06f),
            style = Stroke(width = (stroke * 0.85f).coerceAtLeast(1.1f)),
        )
        drawLine(
            color = color,
            start = Offset(w * 0.53f, h * 0.44f),
            end = Offset(w * 0.53f, h * 0.74f),
            strokeWidth = (stroke * 0.85f).coerceAtLeast(1.1f),
        )
    }
}

@Composable
private fun NetworkSignalBarsIcon(
    bars: Int,
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val count = 4
        val gap = w * 0.10f
        val barW = ((w - gap * (count - 1)) / count.toFloat()).coerceAtLeast(1.5f)
        val fractions = floatArrayOf(0.28f, 0.50f, 0.74f, 0.96f)
        val dimColor = activeColor.copy(alpha = 0.26f)
        val safeBars = bars.coerceIn(0, 4)
        for (i in 0 until count) {
            val frac = fractions[i]
            val barH = h * frac
            val x = i * (barW + gap)
            val y = h - barH
            drawRoundRect(
                color = if (i < safeBars) activeColor else dimColor,
                topLeft = Offset(x, y),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW * 0.35f, barW * 0.35f),
            )
        }
    }
}

@Composable
private fun WifiStrengthVectorIcon(
    bars: Int,
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.14f).coerceAtLeast(1.4f)
        val safeBars = if (bars in 0..4) bars else 3
        val dimColor = activeColor.copy(alpha = 0.25f)
        val cx = w * 0.50f
        val cy = h * 0.80f
        drawCircle(
            color = if (safeBars >= 1) activeColor else dimColor,
            radius = (size.minDimension * 0.09f).coerceAtLeast(1.3f),
            center = Offset(cx, cy),
        )
        val arcRadii = floatArrayOf(w * 0.24f, w * 0.41f, w * 0.58f)
        for (idx in arcRadii.indices) {
            val r = arcRadii[idx]
            val lit = safeBars >= (idx + 2)
            drawArc(
                color = if (lit) activeColor else dimColor,
                startAngle = 225f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun MiniNetworkStatusBadge(
    mode: String,
    name: String,
    type: String,
    bars: Int,
    roaming: Boolean,
    onClick: (() -> Unit)? = null,
) {
    if (mode.isBlank()) return
    val wp = LocalWpColors.current
    val greenInk = if (wp.isDark) GlassEmerald else Color(0xFF0E7A36)
    val tint = resolveNetworkToneColor(
        mode = mode,
        bars = bars,
        roaming = roaming,
        greenInk = greenInk,
        wp = wp,
    )
    val label = when (mode) {
        "wifi" -> {
            val q = networkQualityLabel(bars)
            val base = name.ifBlank { "Wi-Fi" }
            if (bars in 0..4) "$base · $q" else base
        }
        "mobile" -> {
            val carrier = name.ifBlank { "SIM" }
            if (type.isNotBlank() && !carrier.contains(type, ignoreCase = true)) {
                "$carrier $type"
            } else {
                carrier
            }
        }
        else -> name.ifBlank { type.ifBlank { "Wired" } }
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = 0.16f))
            .border(1.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
            .let { mod -> if (onClick != null) mod.hyperClickable(enabled = true, onClick = onClick) else mod }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        when (mode) {
            "wifi" -> WifiStrengthVectorIcon(
                bars = bars,
                activeColor = tint,
                modifier = Modifier.size(13.dp),
            )
            "mobile" -> SimCardVectorIcon(
                color = tint,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
        if (mode == "mobile" && bars in 0..4) {
            NetworkSignalBarsIcon(
                bars = bars,
                activeColor = tint,
                modifier = Modifier.size(width = 13.dp, height = 11.dp),
            )
        }
    }
}

// ---- Full-Screen Policy Gates (Blocked / Maintenance / Force Update) ----

@Composable
fun AccountBlockedScreen(
    blockInfo: BlockedUserInfo,
    onSignOut: () -> Unit,
) {
    val wp = LocalWpColors.current
    SystemBars(light = !wp.isDark, color = wp.bg)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(wp.bg)
            .statusBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(wp.card)
                .border(1.dp, wp.danger.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Account Restricted", color = wp.danger, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                text = blockInfo.reason.ifBlank { "Your account has been restricted by an administrator." },
                color = wp.ink,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
            )
            Text(text = blockInfo.email, color = wp.muted, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            GradientButton(
                text = "Sign Out",
                enabled = true,
                dark = wp.isDark,
                onClick = onSignOut,
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp,
            )
        }
    }
}

@Composable
fun MaintenanceGateScreen(
    message: String,
    onRetry: () -> Unit,
) {
    val wp = LocalWpColors.current
    SystemBars(light = !wp.isDark, color = wp.bg)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(wp.bg)
            .statusBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(wp.card)
                .border(1.dp, wp.amber.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Maintenance Mode", color = wp.amber, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                text = message.ifBlank { "Watch Party is currently under maintenance. Please try again shortly." },
                color = wp.ink,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            GradientButton(
                text = "Check Again",
                enabled = true,
                dark = wp.isDark,
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp,
            )
        }
    }
}

@Composable
fun ForceUpdateGateScreen(
    minBuild: Int,
    updateState: AppUpdateState,
    onDownload: (AppReleaseInfo) -> Unit,
    onInstallReady: () -> Unit,
    onOpenBrowser: (AppReleaseInfo) -> Unit,
    onRefresh: () -> Unit,
) {
    val wp = LocalWpColors.current
    SystemBars(light = !wp.isDark, color = wp.bg)
    val release = updateState.latestRelease
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(wp.bg)
            .statusBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(wp.card)
                .border(1.dp, (if (wp.isDark) Wa.Green else Wa.GreenDark).copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Update Required", color = (if (wp.isDark) Wa.Green else Wa.GreenDark), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "Your version (v${updateState.currentVersionName}, Build ${updateState.currentVersionCode}) is out of date. Please install Build $minBuild or newer to continue.",
                color = wp.ink,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
            )
            if (updateState.downloading) {
                if (updateState.downloadProgress >= 0f) {
                    LinearProgressIndicator(
                        progress = { updateState.downloadProgress.coerceIn(0f, 1f) },
                        color = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                        trackColor = wp.line,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                } else {
                    LinearProgressIndicator(
                        color = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                        trackColor = wp.line,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    )
                }
            }
            updateState.error?.let { err ->
                Text(text = err, color = wp.danger, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
            when {
                !updateState.downloadedApkPath.isNullOrBlank() -> {
                    GradientButton(
                        text = "Install Update",
                        enabled = true,
                        dark = wp.isDark,
                        onClick = onInstallReady,
                        modifier = Modifier.fillMaxWidth(),
                        height = 44.dp,
                    )
                }
                release != null -> {
                    GradientButton(
                        text = if (updateState.downloading) "Downloading…" else "Download v${release.versionName}",
                        enabled = !updateState.downloading,
                        dark = wp.isDark,
                        onClick = { onDownload(release) },
                        modifier = Modifier.fillMaxWidth(),
                        height = 44.dp,
                    )
                    TextButton(onClick = { onOpenBrowser(release) }) {
                        Text("Open Download Page", color = (if (wp.isDark) Wa.Green else Wa.GreenDark), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> {
                    GradientButton(
                        text = "Check Latest Release",
                        enabled = true,
                        dark = wp.isDark,
                        onClick = onRefresh,
                        modifier = Modifier.fillMaxWidth(),
                        height = 44.dp,
                    )
                }
            }
        }
    }
}
