package com.watchparty.app.feature.home

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.watchparty.app.KeepAliveStatus
import com.watchparty.app.GoogleAccountState
import com.watchparty.app.GradientButton
import com.watchparty.app.HyperSquircleShape
import com.watchparty.app.IosGlass
import com.watchparty.app.IosGlassBackdrop
import com.watchparty.app.IosSegmentedBar
import com.watchparty.app.feature.drive.DriveTriangleLogo
import com.watchparty.app.LocalWpColors
import com.watchparty.app.SavedFriendPair
import com.watchparty.app.SectionCard
import com.watchparty.app.SectionLabel
import com.watchparty.app.StatusDot
import com.watchparty.app.TabularNumStyle
import com.watchparty.app.ThemeMode
import com.watchparty.app.Wa
import com.watchparty.app.WaTextField
import com.watchparty.app.iosGlassSurface
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.db.CallDirection
import com.watchparty.app.core.db.CallLogRecord
import com.watchparty.app.core.db.GroupRoomRecord
import com.watchparty.app.core.db.RoomMetaRecord
import com.watchparty.app.core.db.StarredMessageRecord
import com.watchparty.app.core.i18n.LocaleHelper
import com.watchparty.app.R
import com.watchparty.app.feature.chat.MessageTickIcon
import com.watchparty.app.feature.chat.WallpaperPickerRow
import com.watchparty.app.feature.chat.formatMessageFullTime
import com.watchparty.app.hyperClickable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HomeTab(val label: String) {
    CHATS("Chats"),
    WATCH("Watch"),
    CALLS("Calls"),
    SETTINGS("Settings"),
}

private val SHORT_TIME_FMT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
}

private val SHORT_DAY_FMT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("dd/MM", Locale.getDefault())
}

private fun formatRowTime(tsMs: Long, nowMs: Long): String {
    if (tsMs <= 0L) return ""
    val diff = (nowMs - tsMs).coerceAtLeast(0L)
    return if (diff < 24L * 60L * 60L * 1000L) {
        SHORT_TIME_FMT.get()?.format(Date(tsMs)).orEmpty()
    } else {
        SHORT_DAY_FMT.get()?.format(Date(tsMs)).orEmpty()
    }
}

private fun formatCallDuration(sec: Int): String {
    if (sec <= 0) return ""
    val m = sec / 60
    val s = sec % 60
    return if (m > 0) "${m}m ${s}s" else "${s}s"
}

@Composable
private fun ChatBubbleNavIcon(tint: Color, filled: Boolean, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.16f, h * 0.24f)
            lineTo(w * 0.84f, h * 0.24f)
            quadraticTo(w * 0.90f, h * 0.24f, w * 0.90f, h * 0.34f)
            lineTo(w * 0.90f, h * 0.66f)
            quadraticTo(w * 0.90f, h * 0.76f, w * 0.80f, h * 0.76f)
            lineTo(w * 0.38f, h * 0.76f)
            lineTo(w * 0.18f, h * 0.90f)
            lineTo(w * 0.22f, h * 0.76f)
            quadraticTo(w * 0.10f, h * 0.76f, w * 0.10f, h * 0.66f)
            lineTo(w * 0.10f, h * 0.34f)
            quadraticTo(w * 0.10f, h * 0.24f, w * 0.16f, h * 0.24f)
            close()
        }
        if (filled) {
            drawPath(path, color = tint)
        } else {
            drawPath(path, color = tint, style = Stroke(width = w * 0.085f, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun CallDirectionArrow(direction: CallDirection, size: Dp = 14.dp) {
    val color = if (direction == CallDirection.MISSED) Wa.Red else Wa.Green
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.14f
        if (direction == CallDirection.OUTGOING) {
            drawLine(color, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.78f, h * 0.22f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.42f, h * 0.22f), Offset(w * 0.78f, h * 0.22f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.78f, h * 0.58f), sw, StrokeCap.Round)
        } else {
            drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.22f, h * 0.78f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.22f, h * 0.42f), Offset(w * 0.22f, h * 0.78f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.58f, h * 0.78f), sw, StrokeCap.Round)
        }
    }
}

@Composable
fun WpBottomNavBar(
    selectedTab: HomeTab,
    totalUnread: Int,
    missedCallsCount: Int,
    onSelect: (HomeTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(if (wp.isDark) 14.dp else 8.dp, RoundedCornerShape(999.dp), clip = false)
                .iosGlassSurface(RoundedCornerShape(999.dp), dark = wp.isDark, strong = true)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeTab.entries.forEach { tab ->
                val active = tab == selectedTab
                val tint = if (active) wp.accent else wp.muted
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (active) wp.navIndicator else Color.Transparent)
                        .hyperClickable(pressedScale = 0.93f) { onSelect(tab) }
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier.size(width = 44.dp, height = 22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (tab) {
                                HomeTab.CHATS -> ChatBubbleNavIcon(tint = tint, filled = active, size = 19.dp)
                                HomeTab.WATCH -> Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
                                HomeTab.CALLS -> Icon(Icons.Filled.Call, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                                HomeTab.SETTINGS -> Icon(Icons.Filled.Settings, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
                            }
                            if (tab == HomeTab.CHATS && totalUnread > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(end = 3.dp)
                                        .size(width = if (totalUnread > 9) 19.dp else 15.dp, height = 15.dp)
                                        .clip(CircleShape)
                                        .background(wp.accent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (totalUnread > 99) "99" else totalUnread.toString(),
                                        color = Color.White,
                                        fontSize = 8.5.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        style = TabularNumStyle,
                                    )
                                }
                            }
                            if (tab == HomeTab.CALLS && missedCallsCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(end = 6.dp, top = 1.dp)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(Wa.Red),
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = when (tab) {
                                HomeTab.CHATS -> stringResource(R.string.nav_chats)
                                HomeTab.WATCH -> stringResource(R.string.nav_watch)
                                HomeTab.CALLS -> stringResource(R.string.nav_calls)
                                HomeTab.SETTINGS -> stringResource(R.string.nav_settings)
                            },
                            color = if (active) wp.accent else wp.muted,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun HomeChatsTab(
    account: GoogleAccountState,
    friends: List<SavedFriendPair>,
    groups: List<GroupRoomRecord> = emptyList(),
    roomMetaMap: Map<String, RoomMetaRecord>,
    starredCount: Int,
    nowMs: Long,
    onJoinFriend: (SavedFriendPair) -> Unit,
    onJoinGroup: (GroupRoomRecord) -> Unit = {},
    onCreateGroup: (title: String, emails: List<String>, onDone: (String?) -> Unit) -> Unit = { _, _, cb -> cb(null) },
    onDeleteGroup: (roomCode: String) -> Unit = {},
    onRemoveFriend: (String) -> Unit,
    onTogglePinRoom: (roomCode: String, pinned: Boolean, title: String, email: String) -> Unit,
    onToggleMuteRoom: (roomCode: String, muted: Boolean, title: String, email: String) -> Unit,
    onJoinSelfRoom: () -> Unit,
    onAddFriend: (String, (String?) -> Unit) -> Unit,
    onOpenStarred: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("All") }
    var showAddDialog by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var managingFriend by remember { mutableStateOf<SavedFriendPair?>(null) }
    var managingGroup by remember { mutableStateOf<GroupRoomRecord?>(null) }

    val filters = listOf("All", "Online", "Unread", "Pinned")
    val filteredGroups = remember(groups, roomMetaMap, searchQuery, selectedFilter, nowMs) {
        val q = searchQuery.trim().lowercase(Locale.US)
        groups.filter { g ->
            val meta = roomMetaMap[g.roomCode]
            val delta = nowMs - g.lastActiveMs
            val isGroupLive = g.lastActiveMs > 0L && delta in -30_000L until 90_000L
            val matchesQuery = q.isBlank() ||
                g.title.lowercase(Locale.US).contains(q) ||
                g.memberEmails.any { it.lowercase(Locale.US).contains(q) } ||
                meta?.lastMessagePreview?.lowercase(Locale.US)?.contains(q) == true
            val matchesFilter = when (selectedFilter) {
                "Unread" -> (meta?.unreadCount ?: 0) > 0
                "Pinned" -> meta?.pinned == true
                "Online" -> isGroupLive
                else -> true
            }
            matchesQuery && matchesFilter
        }.sortedWith(
            compareByDescending<GroupRoomRecord> { roomMetaMap[it.roomCode]?.pinned == true }
                .thenByDescending { g ->
                    val d = nowMs - g.lastActiveMs
                    g.lastActiveMs > 0L && d in -30_000L until 90_000L
                }
                .thenByDescending { roomMetaMap[it.roomCode]?.lastMessageTs ?: it.lastActiveMs },
        )
    }
    val filteredFriends = remember(friends, roomMetaMap, searchQuery, selectedFilter, nowMs) {
        val q = searchQuery.trim().lowercase(Locale.US)
        friends.filter { f ->
            val meta = roomMetaMap[f.roomCode]
            val delta = nowMs - f.friendActiveAtMs
            val isLive = f.friendActiveAtMs > 0L && delta in -30_000L until 90_000L
            val matchesQuery = q.isBlank() ||
                f.friendLabel.lowercase(Locale.US).contains(q) ||
                f.friendEmail.lowercase(Locale.US).contains(q) ||
                meta?.lastMessagePreview?.lowercase(Locale.US)?.contains(q) == true
            val matchesFilter = when (selectedFilter) {
                "Online" -> isLive
                "Unread" -> (meta?.unreadCount ?: 0) > 0
                "Pinned" -> meta?.pinned == true
                else -> true
            }
            matchesQuery && matchesFilter
        }.sortedWith(
            compareByDescending<SavedFriendPair> { roomMetaMap[it.roomCode]?.pinned == true }
                .thenByDescending { f ->
                    val d = nowMs - f.friendActiveAtMs
                    f.friendActiveAtMs > 0L && d in -30_000L until 90_000L
                }
                .thenByDescending { roomMetaMap[it.roomCode]?.lastMessageTs ?: 0L },
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "search") {
                Spacer(Modifier.height(4.dp))
                WaTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it.take(80) },
                    placeholder = "Search friends, rooms or messages…",
                    dark = wp.isDark,
                    height = 44.dp,
                    cornerRadius = 22.dp,
                    leading = {
                        Icon(Icons.Filled.Search, contentDescription = null, tint = wp.muted, modifier = Modifier.size(18.dp))
                    },
                )
            }

            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IosSegmentedBar(
                        labels = filters,
                        selectedIndex = filters.indexOf(selectedFilter).coerceAtLeast(0),
                        onSelect = { selectedFilter = filters[it] },
                        dark = wp.isDark,
                        pillStyle = false,
                        height = 30.dp,
                        fontSize = 12.sp,
                    )
                    if (friends.isNotEmpty() || starredCount > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (friends.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .iosGlassSurface(RoundedCornerShape(999.dp), dark = wp.isDark, accentBorder = wp.accent)
                                        .hyperClickable(pressedScale = 0.95f) { showCreateGroupDialog = true }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = null, tint = wp.accent, modifier = Modifier.size(13.dp))
                                    Text(
                                        text = stringResource(R.string.action_create_group),
                                        color = wp.accent,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            if (starredCount > 0) {
                                Row(
                                    modifier = Modifier
                                        .iosGlassSurface(RoundedCornerShape(999.dp), dark = wp.isDark, accentBorder = wp.amber)
                                        .hyperClickable(pressedScale = 0.95f, onClick = onOpenStarred)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.Star, contentDescription = null, tint = wp.amber, modifier = Modifier.size(12.dp))
                                    Text(
                                        text = "Starred ($starredCount)",
                                        color = wp.amber,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        style = TabularNumStyle,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (filteredGroups.isNotEmpty()) {
                item(key = "groups-header") {
                    Spacer(Modifier.height(4.dp))
                    SectionLabel(stringResource(R.string.label_groups), dark = wp.isDark, modifier = Modifier.padding(horizontal = 4.dp))
                }
                item(key = "groups-inset-card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .iosGlassSurface(RoundedCornerShape(22.dp), dark = wp.isDark),
                    ) {
                        filteredGroups.forEachIndexed { idx, group ->
                            val meta = roomMetaMap[group.roomCode]
                            val delta = nowMs - group.lastActiveMs
                            val isGroupLive = group.lastActiveMs > 0L && delta in -30_000L until 90_000L
                            val gInitials = group.title.trim().split(" ").filter { it.isNotBlank() }.take(2)
                                .joinToString("") { it.first().uppercase() }.ifBlank { "GP" }
                            val lastPreview = meta?.lastMessagePreview.orEmpty()
                            val preview = when {
                                isGroupLive -> "In group room now · Tap to join"
                                lastPreview.isNotBlank() -> lastPreview
                                else -> "${group.memberEmails.size} members · Tap to start group room"
                            }
                            val unread = meta?.unreadCount ?: 0
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .hyperClickable(pressedScale = 0.99f) { onJoinGroup(group) }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(HyperSquircleShape)
                                            .background(
                                                Brush.linearGradient(
                                                    if (isGroupLive) listOf(Wa.Accent, Wa.AccentDeep)
                                                    else listOf(Color(0xFF4F46E5), Color(0xFF312E81)),
                                                ),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(gInitials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                    }
                                    if (isGroupLive) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(wp.bg)
                                                .padding(2.dp),
                                        ) {
                                            StatusDot(online = true, size = 8.dp)
                                        }
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = group.title,
                                            color = wp.ink,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = formatRowTime(meta?.lastMessageTs ?: 0L, nowMs),
                                            color = if (unread > 0) wp.accent else wp.muted,
                                            fontSize = 11.sp,
                                            fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Normal,
                                            style = TabularNumStyle,
                                        )
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (!isGroupLive && meta?.lastMessageMine == true && lastPreview.isNotBlank()) {
                                            MessageTickIcon(status = meta.lastMessageStatus, size = 14.dp, defaultTint = wp.muted)
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text(
                                            text = preview,
                                            color = if (isGroupLive) wp.accent else wp.muted,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (meta?.pinned == true) {
                                            Spacer(Modifier.width(4.dp))
                                            Text("PIN", color = wp.accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                        }
                                        if (unread > 0) {
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(width = if (unread > 9) 24.dp else 20.dp, height = 20.dp)
                                                    .clip(CircleShape)
                                                    .background(wp.accent),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (unread > 99) "99+" else unread.toString(),
                                                    color = Color.White,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    style = TabularNumStyle,
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { managingGroup = group },
                                            modifier = Modifier.size(26.dp),
                                        ) {
                                            Icon(Icons.Filled.Settings, contentDescription = "Group options", tint = wp.hint, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                            }
                            if (idx < filteredGroups.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 68.dp),
                                    color = wp.line,
                                    thickness = 0.6.dp,
                                )
                            }
                        }
                    }
                }
            }

            if (filteredFriends.isNotEmpty()) {
                item(key = "friends-inset-card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .iosGlassSurface(RoundedCornerShape(22.dp), dark = wp.isDark),
                    ) {
                        filteredFriends.forEachIndexed { idx, friend ->
                            val meta = roomMetaMap[friend.roomCode]
                            val delta = nowMs - friend.friendActiveAtMs
                            val isLive = friend.friendActiveAtMs > 0L && delta in -30_000L until 90_000L
                            val initials = friend.friendLabel.trim().split(" ").filter { it.isNotBlank() }.take(2)
                                .joinToString("") { it.first().uppercase() }.ifBlank { "WP" }
                            val lastPreview = meta?.lastMessagePreview.orEmpty()
                            val preview = when {
                                isLive -> "In Watch Party room now · Tap to join"
                                lastPreview.isNotBlank() -> lastPreview
                                else -> friend.friendEmail
                            }
                            val unread = meta?.unreadCount ?: 0
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .hyperClickable(pressedScale = 0.99f) { onJoinFriend(friend) }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(HyperSquircleShape)
                                            .background(
                                                Brush.linearGradient(
                                                    if (isLive) listOf(Wa.Accent, Wa.AccentDeep)
                                                    else listOf(Color(0xFF2B3A4D), Color(0xFF1A2433)),
                                                ),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                                    }
                                    if (isLive) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(wp.bg)
                                                .padding(2.dp),
                                        ) {
                                            StatusDot(online = true, size = 8.dp)
                                        }
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = friend.friendLabel.ifBlank { "Friend" },
                                            color = wp.ink,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = formatRowTime(meta?.lastMessageTs ?: 0L, nowMs),
                                            color = if (unread > 0) wp.accent else wp.muted,
                                            fontSize = 11.sp,
                                            fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Normal,
                                            style = TabularNumStyle,
                                        )
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (!isLive && meta?.lastMessageMine == true && meta.lastMessagePreview.isNotBlank()) {
                                            MessageTickIcon(status = meta.lastMessageStatus, size = 14.dp, defaultTint = wp.muted)
                                            Spacer(Modifier.width(4.dp))
                                        }
                                        Text(
                                            text = preview,
                                            color = if (isLive) wp.accent else wp.muted,
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (meta?.pinned == true) {
                                            Spacer(Modifier.width(4.dp))
                                            Text("PIN", color = wp.accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                        }
                                        if (unread > 0) {
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(width = if (unread > 9) 24.dp else 20.dp, height = 20.dp)
                                                    .clip(CircleShape)
                                                    .background(wp.accent),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (unread > 99) "99+" else unread.toString(),
                                                    color = Color.White,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    style = TabularNumStyle,
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { managingFriend = friend },
                                            modifier = Modifier.size(26.dp),
                                        ) {
                                            Icon(Icons.Filled.Settings, contentDescription = "Room options", tint = wp.hint, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                            }
                            if (idx < filteredFriends.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 70.dp),
                                    color = wp.line,
                                    thickness = 0.6.dp,
                                )
                            }
                        }
                    }
                }
            }

            if (filteredFriends.isEmpty() && filteredGroups.isEmpty()) {
                item(key = "empty") {
                    SectionCard(dark = wp.isDark, padding = 20.dp) {
                        Text(
                            text = if (friends.isEmpty()) {
                                "No friends added yet. Tap + below to add a friend's Gmail and start watching together."
                            } else {
                                "No chats match this filter."
                            },
                            color = wp.muted,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    }
                }
            }

            item(key = "self-room") {
                val selfMeta = roomMetaMap[account.selfRoomCode]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .hyperClickable(enabled = account.selfRoomCode.isNotBlank(), pressedScale = 0.985f, onClick = onJoinSelfRoom)
                        .iosGlassSurface(RoundedCornerShape(20.dp), dark = wp.isDark)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(HyperSquircleShape)
                            .background(wp.accentSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = wp.accent, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Personal Sync Room", color = wp.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = selfMeta?.lastMessagePreview?.ifBlank { null } ?: "Watch between your own devices",
                            color = wp.muted,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = wp.muted)
                }
                Spacer(Modifier.height(86.dp))
            }
        }

        // Sleek frosted circular "+" button to add a friend
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 18.dp, bottom = 14.dp)
                .size(52.dp)
                .shadow(10.dp, CircleShape)
                .hyperClickable(pressedScale = 0.92f) { showAddDialog = true }
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Wa.Accent, Wa.AccentDeep)))
                .border(1.dp, Color(0x44FFFFFF), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add friend", tint = Color.White, modifier = Modifier.size(24.dp))
        }
    }

    if (showCreateGroupDialog) {
        var groupName by remember { mutableStateOf("") }
        var selectedEmails by remember { mutableStateOf(setOf<String>()) }
        var creating by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!creating) showCreateGroupDialog = false },
            shape = RoundedCornerShape(28.dp),
            containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = { Text("Create Group Watch Party") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WaTextField(
                        value = groupName,
                        onValueChange = { groupName = it.take(48) },
                        placeholder = "Group name (e.g. Movie Night)",
                        dark = wp.isDark,
                        modifier = Modifier.fillMaxWidth(),
                        height = 44.dp,
                    )
                    Text("Pick friends (up to 11):", color = wp.muted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(friends, key = { "sel-${it.id}" }) { f ->
                            val picked = f.friendEmail in selectedEmails
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .iosGlassSurface(RoundedCornerShape(14.dp), dark = wp.isDark, accentBorder = if (picked) wp.accent else null)
                                    .clickable {
                                        selectedEmails = if (picked) {
                                            selectedEmails - f.friendEmail
                                        } else if (selectedEmails.size < 11) {
                                            selectedEmails + f.friendEmail
                                        } else {
                                            selectedEmails
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.friendLabel, color = wp.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(f.friendEmail, color = wp.muted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(if (picked) "Added" else "Pick", color = if (picked) wp.accent else wp.muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !creating && selectedEmails.isNotEmpty(),
                    onClick = {
                        creating = true
                        onCreateGroup(groupName, selectedEmails.toList()) { note ->
                            creating = false
                            showCreateGroupDialog = false
                            Toast.makeText(
                                context,
                                note ?: "Group created!",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                ) {
                    Text(if (creating) "Creating…" else "Create", color = wp.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateGroupDialog = false }) {
                    Text("Cancel", color = wp.muted)
                }
            },
        )
    }

    if (showAddDialog) {
        var email by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!saving) showAddDialog = false },
            shape = RoundedCornerShape(28.dp),
            containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = { Text("Add friend by Gmail") },
            text = {
                WaTextField(
                    value = email,
                    onValueChange = { email = it.take(160) },
                    placeholder = "friend@gmail.com",
                    dark = wp.isDark,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                    leading = { Icon(Icons.Filled.Email, contentDescription = null, tint = wp.accent, modifier = Modifier.size(18.dp)) },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !saving && email.contains("@"),
                    onClick = {
                        saving = true
                        onAddFriend(email) { err ->
                            saving = false
                            if (err == null) {
                                Toast.makeText(context, "Friend added!", Toast.LENGTH_SHORT).show()
                                showAddDialog = false
                            } else {
                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text(if (saving) "Adding…" else "Add", color = wp.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel", color = wp.muted)
                }
            },
        )
    }

    val target = managingFriend
    if (target != null) {
        val meta = roomMetaMap[target.roomCode]
        val pinned = meta?.pinned == true
        val muted = meta?.muted == true
        AlertDialog(
            onDismissRequest = { managingFriend = null },
            shape = RoundedCornerShape(28.dp),
            containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = { Text(target.friendLabel.ifBlank { target.friendEmail }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        onTogglePinRoom(target.roomCode, !pinned, target.friendLabel, target.friendEmail)
                        managingFriend = null
                    }) {
                        Text(if (pinned) "Unpin chat" else "Pin chat to top", color = wp.accent)
                    }
                    TextButton(onClick = {
                        onToggleMuteRoom(target.roomCode, !muted, target.friendLabel, target.friendEmail)
                        managingFriend = null
                    }) {
                        Text(if (muted) "Unmute notifications" else "Mute notifications", color = wp.ink)
                    }
                    TextButton(onClick = {
                        onRemoveFriend(target.id)
                        managingFriend = null
                    }) {
                        Text("Remove friend", color = Wa.Red)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { managingFriend = null }) {
                    Text("Close", color = wp.muted)
                }
            },
        )
    }

    val targetGroup = managingGroup
    if (targetGroup != null) {
        val gMeta = roomMetaMap[targetGroup.roomCode]
        val pinned = gMeta?.pinned == true
        val muted = gMeta?.muted == true
        AlertDialog(
            onDismissRequest = { managingGroup = null },
            shape = RoundedCornerShape(28.dp),
            containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
            titleContentColor = wp.ink,
            textContentColor = wp.ink,
            title = { Text(targetGroup.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        onTogglePinRoom(targetGroup.roomCode, !pinned, targetGroup.title, "")
                        managingGroup = null
                    }) {
                        Text(if (pinned) "Unpin group" else "Pin group to top", color = wp.accent)
                    }
                    TextButton(onClick = {
                        onToggleMuteRoom(targetGroup.roomCode, !muted, targetGroup.title, "")
                        managingGroup = null
                    }) {
                        Text(if (muted) "Unmute notifications" else "Mute notifications", color = wp.ink)
                    }
                    TextButton(onClick = {
                        onDeleteGroup(targetGroup.roomCode)
                        managingGroup = null
                    }) {
                        Text("Remove group", color = Wa.Red)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { managingGroup = null }) {
                    Text("Close", color = wp.muted)
                }
            },
        )
    }
}

@Composable
fun HomeWatchTab(
    friends: List<SavedFriendPair>,
    nowMs: Long,
    driveConnected: Boolean = false,
    driveAccountEmail: String = "",
    onOpenGoogleDrive: () -> Unit = {},
    onJoinSelfRoom: () -> Unit,
    onJoinFriend: (SavedFriendPair) -> Unit,
    onQuickPlayLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    var link by remember { mutableStateOf("") }
    val liveFriends = remember(friends, nowMs) {
        friends.filter { f ->
            val d = nowMs - f.friendActiveAtMs
            f.friendActiveAtMs > 0L && d in -30_000L until 90_000L
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionCard(dark = wp.isDark, padding = 18.dp) {
            SectionLabel("Quick Watch", dark = wp.isDark)
            Spacer(Modifier.height(6.dp))
            Text("Paste any YouTube, Spotify, or Google Drive link to open a synced room instantly.", color = wp.muted, fontSize = 12.5.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(12.dp))
            WaTextField(
                value = link,
                onValueChange = { link = it.take(300) },
                placeholder = "YouTube, Spotify, or drive.google.com link",
                dark = wp.isDark,
                height = 48.dp,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (link.isNotBlank()) onQuickPlayLink(link.trim()) }),
            )
            Spacer(Modifier.height(10.dp))
            GradientButton(
                text = "Open in Watch Party",
                enabled = link.isNotBlank(),
                onClick = { onQuickPlayLink(link.trim()) },
                modifier = Modifier.fillMaxWidth(),
                height = 46.dp,
            )
        }

        SectionCard(dark = wp.isDark, padding = 16.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .hyperClickable(pressedScale = 0.985f, onClick = onOpenGoogleDrive),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .iosGlassSurface(
                            shape = HyperSquircleShape,
                            dark = wp.isDark,
                            accentBorder = if (driveConnected) wp.accent.copy(alpha = 0.34f) else null,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    DriveTriangleLogo(size = 24.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.label_google_drive),
                        color = wp.ink,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                    Text(
                        text = if (driveConnected) {
                            driveAccountEmail.ifBlank { "Connected · Browse & stream Drive videos" }
                        } else {
                            "Sign in to browse folders & stream Drive videos"
                        },
                        color = if (driveConnected) wp.accent else wp.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (driveConnected) "Browse" else "Connect",
                    color = wp.accent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
        }

        if (liveFriends.isNotEmpty()) {
            SectionCard(dark = wp.isDark, padding = 16.dp) {
                SectionLabel("Live Rooms Now", dark = wp.isDark)
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    liveFriends.forEach { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .hyperClickable(pressedScale = 0.98f) { onJoinFriend(f) }
                                .iosGlassSurface(
                                    shape = RoundedCornerShape(14.dp),
                                    dark = wp.isDark,
                                    accentBorder = Wa.Green.copy(alpha = 0.32f),
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusDot(online = true, size = 10.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.friendLabel, color = wp.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text("Waiting in room · Tap to join", color = wp.accent, fontSize = 11.5.sp)
                            }
                            Text("Join", color = wp.accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        SectionCard(dark = wp.isDark, padding = 16.dp) {
            SectionLabel("Solo / Dual Device", dark = wp.isDark)
            Spacer(Modifier.height(8.dp))
            GradientButton(
                text = "Open Personal Sync Room",
                enabled = true,
                onClick = onJoinSelfRoom,
                modifier = Modifier.fillMaxWidth(),
                height = 46.dp,
            )
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
fun HomeCallsTab(
    callLogs: List<CallLogRecord>,
    friends: List<SavedFriendPair>,
    nowMs: Long,
    onCallBack: (CallLogRecord) -> Unit,
    onCallFriend: (SavedFriendPair) -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel("Recent Invites & Calls", dark = wp.isDark)
                Spacer(Modifier.weight(1f))
                if (callLogs.isNotEmpty()) {
                    Text(
                        text = "Clear",
                        color = Wa.Red,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClearLogs)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
        if (callLogs.isEmpty()) {
            item(key = "empty") {
                SectionCard(dark = wp.isDark, padding = 20.dp) {
                    Text(
                        "No recent room invites or voice calls yet.",
                        color = wp.muted,
                        fontSize = 13.sp,
                    )
                }
            }
        } else {
            items(callLogs, key = { it.id }) { log ->
                val durStr = formatCallDuration(log.durationSec)
                val logInitials = log.peerName.trim().split(" ").filter { it.isNotBlank() }.take(2)
                    .joinToString("") { it.first().uppercase() }.ifBlank { "WP" }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .hyperClickable(pressedScale = 0.985f) { onCallBack(log) }
                        .iosGlassSurface(
                            shape = RoundedCornerShape(18.dp),
                            dark = wp.isDark,
                            accentBorder = if (log.direction == CallDirection.MISSED) Wa.Red.copy(alpha = 0.32f) else null,
                        )
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(HyperSquircleShape)
                            .background(
                                Brush.linearGradient(
                                    if (log.direction == CallDirection.MISSED) {
                                        listOf(Color(0xFF9F233A), Color(0xFF561220))
                                    } else {
                                        listOf(wp.accent, Wa.AccentDeep)
                                    },
                                ),
                            )
                            .border(0.75.dp, Color(0x30FFFFFF), HyperSquircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = logInitials,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = log.peerName,
                            color = if (log.direction == CallDirection.MISSED) Wa.Red else wp.ink,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            CallDirectionArrow(direction = log.direction, size = 13.dp)
                            val label = when (log.direction) {
                                CallDirection.OUTGOING -> "Outgoing"
                                CallDirection.INCOMING -> "Incoming"
                                CallDirection.MISSED -> "Missed"
                            }
                            Text(
                                text = "$label · ${formatRowTime(log.startedAtMs, nowMs)}" + if (durStr.isNotBlank()) " · $durStr" else "",
                                color = wp.muted,
                                fontSize = 11.5.sp,
                                style = TabularNumStyle,
                            )
                        }
                    }
                    Icon(Icons.Filled.Call, contentDescription = "Call back", tint = wp.accent, modifier = Modifier.size(20.dp))
                }
            }
        }
        if (friends.isNotEmpty()) {
            item(key = "quick-call-title") {
                Spacer(Modifier.height(10.dp))
                SectionLabel("Quick Call a Friend", dark = wp.isDark)
                Spacer(Modifier.height(4.dp))
            }
            item(key = "quick-call-group") {
                SectionCard(dark = wp.isDark, padding = 4.dp) {
                    friends.forEachIndexed { idx, f ->
                        val qcInitials = f.friendLabel.trim().split(" ").filter { it.isNotBlank() }.take(2)
                            .joinToString("") { it.first().uppercase() }.ifBlank { "WP" }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .hyperClickable(pressedScale = 0.985f) { onCallFriend(f) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(HyperSquircleShape)
                                    .background(Brush.linearGradient(listOf(wp.accent, Wa.AccentDeep)))
                                    .border(0.75.dp, Color(0x2EFFFFFF), HyperSquircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(qcInitials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = f.friendLabel,
                                    color = wp.ink,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (f.friendEmail.isNotBlank()) {
                                    Text(
                                        text = f.friendEmail,
                                        color = wp.muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .iosGlassSurface(
                                        shape = RoundedCornerShape(999.dp),
                                        dark = wp.isDark,
                                        accentBorder = wp.accent.copy(alpha = 0.36f),
                                    )
                                    .padding(horizontal = 11.dp, vertical = 5.dp),
                            ) {
                                Text("Ring", color = wp.accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                        if (idx < friends.lastIndex) {
                            HorizontalDivider(
                                color = wp.line.copy(alpha = 0.65f),
                                modifier = Modifier.padding(start = 60.dp, end = 10.dp),
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
fun HomeSettingsTab(
    account: GoogleAccountState,
    displayName: String,
    themeMode: Int,
    wallpaperId: Int,
    appLockEnabled: Boolean,
    appLockTimeoutSec: Int,
    appLockSupported: Boolean,
    readReceiptsEnabled: Boolean,
    typingIndicatorsEnabled: Boolean,
    shareCallStatusEnabled: Boolean = true,
    usageAccessGranted: Boolean = false,
    notifAccessGranted: Boolean = false,
    inviteRingtoneEnabled: Boolean,
    appLanguage: String = "",
    fcmStatus: String = "Initializing",
    outboxPendingCount: Int = 0,
    starredCount: Int,
    keepAliveStatus: KeepAliveStatus,
    presenceActive: Boolean = false,
    driveConnected: Boolean = false,
    driveAccountEmail: String = "",
    isAdmin: Boolean,
    versionLabel: String,
    onEditName: (String) -> Unit,
    onSignOut: () -> Unit,
    onOpenGoogleDrive: () -> Unit = {},
    onSelectThemeMode: (Int) -> Unit,
    onSelectLanguage: (String) -> Unit = {},
    onSelectWallpaper: (Int) -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onSelectLockTimeout: (Int) -> Unit,
    onToggleReadReceipts: (Boolean) -> Unit,
    onToggleTypingIndicators: (Boolean) -> Unit,
    onToggleShareCallStatus: (Boolean) -> Unit = {},
    onOpenUsageAccess: () -> Unit = {},
    onOpenNotifAccess: () -> Unit = {},
    onToggleInviteRingtone: (Boolean) -> Unit,
    onFlushOutbox: () -> Unit = {},
    onRetryFcm: () -> Unit = {},
    onOpenStarred: () -> Unit,
    onEnableBatteryUnrestricted: () -> Unit,
    onEnableNotifications: () -> Unit,
    onOpenExactAlarms: () -> Unit = {},
    onStartKeepAliveService: () -> Unit = {},
    onOpenAutostart: () -> Unit,
    onOpenOemBattery: () -> Unit = {},
    onCheckUpdates: () -> Unit,
    onOpenAdmin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    var showEditName by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf("") }
    val effName = displayName.ifBlank { account.displayName.ifBlank { "Watch Party User" } }
    val initials = effName.trim().split(" ").filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifBlank { "WP" }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Profile card
        SectionCard(dark = wp.isDark, padding = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(HyperSquircleShape)
                        .background(Brush.linearGradient(listOf(wp.accent, Wa.AccentDeep)))
                        .border(1.dp, Color(0x38FFFFFF), HyperSquircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(effName, color = wp.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(account.email.ifBlank { "Not signed in" }, color = wp.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (account.signedIn) {
                    IconButton(onClick = { draftName = effName; showEditName = true }) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit name", tint = wp.accent, modifier = Modifier.size(19.dp))
                    }
                }
            }
            if (account.signedIn) {
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = wp.line)
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Google Sync connected", color = wp.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Sign out",
                        color = Wa.Red,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSignOut).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = wp.line)
            Spacer(Modifier.height(4.dp))
            SettingLinkRow(
                title = stringResource(R.string.label_google_drive),
                badge = if (driveConnected) driveAccountEmail.ifBlank { "Connected" } else "Connect",
                good = driveConnected,
                onClick = onOpenGoogleDrive,
            )
        }

        // Appearance
        SectionCard(dark = wp.isDark, padding = 16.dp) {
            SectionLabel("Appearance", dark = wp.isDark)
            Spacer(Modifier.height(10.dp))
            val themeModes = remember { listOf(ThemeMode.SYSTEM, ThemeMode.DARK, ThemeMode.LIGHT) }
            IosSegmentedBar(
                labels = themeModes.map { ThemeMode.label(it) },
                selectedIndex = themeModes.indexOf(themeMode).coerceAtLeast(0),
                onSelect = { onSelectThemeMode(themeModes[it]) },
                dark = wp.isDark,
                height = 34.dp,
            )
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.label_language), color = wp.muted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            val langTags = remember { listOf(LocaleHelper.SYSTEM, LocaleHelper.ENGLISH, LocaleHelper.HINDI) }
            val currentLang = LocaleHelper.normalize(appLanguage)
            IosSegmentedBar(
                labels = langTags.map { LocaleHelper.label(it) },
                selectedIndex = langTags.indexOf(currentLang).coerceAtLeast(0),
                onSelect = { onSelectLanguage(langTags[it]) },
                dark = wp.isDark,
                height = 34.dp,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Default Chat Wallpaper", color = wp.muted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                Text("Swipe →", color = wp.muted.copy(alpha = 0.72f), fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(8.dp))
            WallpaperPickerRow(selectedId = wallpaperId, onSelect = onSelectWallpaper)
        }

        // Privacy & Security
        SectionCard(dark = wp.isDark, padding = 16.dp) {
            SectionLabel("Privacy & Security", dark = wp.isDark)
            Spacer(Modifier.height(8.dp))
            SettingToggleRow(
                title = "Biometric App Lock",
                subtitle = if (appLockSupported) "Require fingerprint, face, or device PIN" else "Set up a screen lock on this phone first",
                checked = appLockEnabled,
                enabled = appLockSupported,
                onCheckedChange = onToggleAppLock,
            )
            if (appLockEnabled && appLockSupported) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0 to "Immediately", 60 to "After 1 min", 300 to "After 5 min").forEach { (sec, label) ->
                        val active = appLockTimeoutSec == sec
                        Box(
                            modifier = Modifier
                                .iosGlassSurface(
                                    shape = RoundedCornerShape(10.dp),
                                    dark = wp.isDark,
                                    accentBorder = if (active) wp.accent else null,
                                )
                                .clickable { onSelectLockTimeout(sec) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(label, color = if (active) wp.accent else wp.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            HorizontalDivider(color = wp.line, modifier = Modifier.padding(vertical = 6.dp))
            SettingToggleRow(
                title = "Read Receipts (Blue ticks)",
                subtitle = "Let friends see when you've read room messages",
                checked = readReceiptsEnabled,
                onCheckedChange = onToggleReadReceipts,
            )
            HorizontalDivider(color = wp.line, modifier = Modifier.padding(vertical = 6.dp))
            SettingToggleRow(
                title = "Typing Indicators",
                subtitle = "Show \"typing…\" status inside room chat",
                checked = typingIndicatorsEnabled,
                onCheckedChange = onToggleTypingIndicators,
            )
            HorizontalDivider(color = wp.line, modifier = Modifier.padding(vertical = 6.dp))
            SettingToggleRow(
                title = "Share call status",
                subtitle = "Show call status & live running apps in Admin Devices (requires Usage Access)",
                checked = shareCallStatusEnabled,
                onCheckedChange = onToggleShareCallStatus,
            )
            if (shareCallStatusEnabled) {
                SettingLinkRow(
                    title = "Usage Access (On-screen app)",
                    badge = if (usageAccessGranted) "Enabled" else "Action needed",
                    good = usageAccessGranted,
                    onClick = onOpenUsageAccess,
                )
                SettingLinkRow(
                    title = "Background App Access (Live)",
                    badge = if (notifAccessGranted) "Enabled" else "Optional",
                    good = notifAccessGranted,
                    onClick = onOpenNotifAccess,
                )
            }
            HorizontalDivider(color = wp.line, modifier = Modifier.padding(vertical = 6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenStarred)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = wp.amber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text("Starred Messages", color = wp.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text(starredCount.toString(), color = wp.muted, fontSize = 12.sp, style = TabularNumStyle)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = wp.muted, modifier = Modifier.size(18.dp))
            }
        }

        // Notifications & Keep-Alive
        SectionCard(dark = wp.isDark, padding = 16.dp) {
            SectionLabel("Notifications & Background", dark = wp.isDark)
            Spacer(Modifier.height(8.dp))
            SettingToggleRow(
                title = "Invite Ringtone & Vibration",
                subtitle = "Play ringtone for full-screen incoming invites",
                checked = inviteRingtoneEnabled,
                onCheckedChange = onToggleInviteRingtone,
            )
            HorizontalDivider(color = wp.line, modifier = Modifier.padding(vertical = 6.dp))
            SettingLinkRow(
                title = "Battery optimization",
                badge = if (keepAliveStatus.batteryUnrestricted) "Unrestricted" else "Action needed",
                good = keepAliveStatus.batteryUnrestricted,
                onClick = onEnableBatteryUnrestricted,
            )
            SettingLinkRow(
                title = "System notifications",
                badge = if (keepAliveStatus.notificationsGranted) "Enabled" else "Off",
                good = keepAliveStatus.notificationsGranted,
                onClick = onEnableNotifications,
            )
            SettingLinkRow(
                title = "Alarms & reminders",
                badge = if (keepAliveStatus.exactAlarmsAllowed) "Allowed" else "Action needed",
                good = keepAliveStatus.exactAlarmsAllowed,
                onClick = onOpenExactAlarms,
            )
            SettingLinkRow(
                title = "Keep-Alive Service",
                badge = if (presenceActive) "Active" else "Tap to start",
                good = presenceActive,
                onClick = onStartKeepAliveService,
            )
            SettingLinkRow(
                title = "OEM Autostart",
                badge = "Open",
                good = true,
                onClick = onOpenAutostart,
            )
            if (keepAliveStatus.isXiaomiHyperOs || keepAliveStatus.hasOemBatteryScreen) {
                SettingLinkRow(
                    title = "${keepAliveStatus.oemLabel} battery",
                    badge = "No restrictions",
                    good = keepAliveStatus.batteryUnrestricted,
                    onClick = onOpenOemBattery,
                )
            }
            if (keepAliveStatus.isXiaomiHyperOs) {
                Text(
                    text = "For instant recovery after Recents swipe or RAM Boost: enable Autostart, set battery to No restrictions, and lock Watch Party in Recents.",
                    color = wp.muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            SettingLinkRow(
                title = stringResource(R.string.label_push_sync),
                badge = fcmStatus,
                good = fcmStatus == "Synced",
                onClick = onRetryFcm,
            )
            SettingLinkRow(
                title = stringResource(R.string.label_offline_queue),
                badge = if (outboxPendingCount > 0) "$outboxPendingCount pending" else "Clear",
                good = outboxPendingCount == 0,
                onClick = onFlushOutbox,
            )
        }

        // App & Updates
        SectionCard(dark = wp.isDark, padding = 16.dp) {
            SectionLabel("App & Updates", dark = wp.isDark)
            Spacer(Modifier.height(8.dp))
            SettingLinkRow("Check for updates", badge = versionLabel, good = true, onClick = onCheckUpdates)
            if (isAdmin) {
                SettingLinkRow("Admin Dashboard", badge = "Open", good = true, onClick = onOpenAdmin)
            }
        }
        Spacer(Modifier.height(36.dp))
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
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = draftName.trim()
                    if (clean.isNotBlank()) onEditName(clean)
                    showEditName = false
                }) { Text("Save", color = wp.accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showEditName = false }) { Text("Cancel", color = wp.muted) }
            },
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val wp = LocalWpColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) wp.ink else wp.muted, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = wp.muted, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = wp.accent,
                checkedBorderColor = wp.accent,
                uncheckedThumbColor = if (wp.isDark) Color(0xFFD0D8E4) else Color.White,
                uncheckedTrackColor = if (wp.isDark) Color(0x24FFFFFF) else Color(0xFFD1D9E4),
                uncheckedBorderColor = if (wp.isDark) Color(0x36FFFFFF) else Color(0xFFBAC4D0),
                disabledUncheckedThumbColor = wp.muted.copy(alpha = 0.5f),
                disabledUncheckedTrackColor = wp.field,
                disabledUncheckedBorderColor = wp.line,
            ),
        )
    }
}

@Composable
private fun SettingLinkRow(title: String, badge: String, good: Boolean, onClick: () -> Unit) {
    val wp = LocalWpColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = wp.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Text(badge, color = if (good) wp.accent else Wa.Amber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = wp.muted, modifier = Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalStarredSheet(
    starred: List<StarredMessageRecord>,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = wp.amber, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Starred Messages", color = wp.ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (starred.isEmpty()) {
                    item {
                        Text(
                            "No starred messages yet. Long-press any message in a room chat and select Star.",
                            color = wp.muted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 20.dp),
                        )
                    }
                } else {
                    items(starred, key = { "${it.roomCode}-${it.msgId}" }) { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .iosGlassSurface(RoundedCornerShape(16.dp), dark = wp.isDark)
                                .padding(12.dp),
                        ) {
                            Text(
                                text = "${item.senderName} · ${item.roomTitle}",
                                color = wp.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(ChatProtocol.humanPreview(item.text), color = wp.ink, fontSize = 13.sp)
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = formatMessageFullTime(item.ts),
                                color = wp.muted,
                                fontSize = 10.sp,
                                style = TabularNumStyle,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppLockOverlayScreen(
    errorMessage: String?,
    onUnlockClick: () -> Unit,
) {
    val wp = LocalWpColors.current
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        IosGlassBackdrop(dark = wp.isDark)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .iosGlassSurface(
                        shape = HyperSquircleShape,
                        dark = wp.isDark,
                        accentBorder = wp.accent.copy(alpha = 0.36f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = wp.accent, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text("Watch Party Locked", color = wp.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Unlock with fingerprint, face, or screen lock to access your rooms and messages.",
                color = wp.muted,
                fontSize = 13.sp,
            )
            if (!errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(errorMessage, color = Wa.Red, fontSize = 12.sp)
            }
            Spacer(Modifier.height(24.dp))
            GradientButton(
                text = "Unlock",
                enabled = true,
                onClick = onUnlockClick,
                modifier = Modifier.width(180.dp),
                height = 48.dp,
            )
        }
    }
}
