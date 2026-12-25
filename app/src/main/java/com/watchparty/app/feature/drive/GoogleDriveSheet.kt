package com.watchparty.app.feature.drive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.watchparty.app.IosGlass
import com.watchparty.app.LocalWpColors
import com.watchparty.app.onAccentInk
import com.watchparty.app.Wa
import com.watchparty.app.WaTextField
import com.watchparty.app.iosGlassSurface
import com.watchparty.app.core.drive.DriveFileItem
import com.watchparty.app.core.drive.DriveFilter
import com.watchparty.app.core.drive.DriveUiState
import com.watchparty.app.core.drive.GoogleDriveManager

private sealed interface DriveConfirmDialogState {
    data object CreateFolderInput : DriveConfirmDialogState
    data object BackupRoomConfirm : DriveConfirmDialogState
    data object DisconnectConfirm : DriveConfirmDialogState
    data class RenameInput(val file: DriveFileItem) : DriveConfirmDialogState
    data class SharePublicConfirm(val file: DriveFileItem) : DriveConfirmDialogState
    data class ShareToChatChoice(val file: DriveFileItem) : DriveConfirmDialogState
    data class TrashConfirm(val file: DriveFileItem) : DriveConfirmDialogState
    data class DeletePermanentConfirm(val file: DriveFileItem) : DriveConfirmDialogState
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GoogleDriveSheet(
    state: DriveUiState,
    firebaseSignedIn: Boolean,
    inRoom: Boolean,
    accentColor: Color = Wa.Accent,
    onConnectDrive: () -> Unit,
    onDisconnectDrive: () -> Unit,
    onRefresh: () -> Unit,
    onOpenFolder: (DriveFileItem) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSearchSubmit: (String) -> Unit,
    onSelectFilter: (DriveFilter) -> Unit,
    onPlayFile: (DriveFileItem) -> Unit,
    onQueueFile: (DriveFileItem) -> Unit,
    onCreateFolder: (String, (Result<DriveFileItem>) -> Unit) -> Unit,
    onRenameFile: (DriveFileItem, String, (Result<DriveFileItem>) -> Unit) -> Unit,
    onShareFilePublic: (DriveFileItem, (Result<String>) -> Unit) -> Unit,
    onShareFileToChat: (DriveFileItem, Boolean, (String?) -> Unit) -> Unit,
    onBackupRoom: ((Result<DriveFileItem>) -> Unit) -> Unit,
    onTrashFile: (DriveFileItem, (Result<Unit>) -> Unit) -> Unit,
    onDeleteFile: (DriveFileItem, (Result<Unit>) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val effectiveAccent = wp.accent
    val sheetContainerColor = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmDialog by remember { mutableStateOf<DriveConfirmDialogState?>(null) }
    var draftName by remember { mutableStateOf("") }

    LaunchedEffect(state.connected) {
        if (state.connected && state.files.isEmpty() && !state.loading && state.error == null) {
            onRefresh()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = sheetContainerColor,
        contentColor = wp.ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = wp.muted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DriveTriangleLogo(size = 28.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Google Drive",
                        color = wp.ink,
                        fontSize = 18.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                    Text(
                        text = when {
                            state.connected && state.accountEmail.isNotBlank() -> state.accountEmail
                            state.connected -> "Connected · Live Drive access"
                            else -> "Stream Drive videos, share links & back up chat"
                        },
                        color = if (state.connected) effectiveAccent else wp.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                if (state.connected) {
                    IconButton(
                        onClick = onRefresh,
                        enabled = !state.loading && !state.busy,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh Drive",
                            tint = wp.ink,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(wp.card)
                            .border(1.dp, wp.line, RoundedCornerShape(10.dp))
                            .clickable { confirmDialog = DriveConfirmDialogState.DisconnectConfirm }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "Disconnect",
                            color = wp.danger,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            }

            if (!state.connected) {
                DriveConnectPanel(
                    firebaseSignedIn = firebaseSignedIn,
                    connecting = state.connecting,
                    needsReauth = state.needsReauth,
                    error = state.error,
                    accentColor = effectiveAccent,
                    onConnect = onConnectDrive,
                )
            } else {
                // Search box
                WaTextField(
                    value = state.searchQuery,
                    onValueChange = { onSearchQueryChange(it) },
                    placeholder = "Search files & folders in Google Drive…",
                    dark = dark,
                    height = 46.dp,
                    cornerRadius = 23.dp,
                    leading = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null,
                            tint = effectiveAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailing = {
                        if (state.searchQuery.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    onSearchQueryChange("")
                                    onSearchSubmit("")
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Clear search",
                                    tint = wp.muted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearchSubmit(state.searchQuery) }),
                )

                // Filter chips & quick actions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DriveFilter.entries.forEach { f ->
                        val active = state.filter == f
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) effectiveAccent.copy(alpha = 0.20f) else wp.card)
                                .border(
                                    1.dp,
                                    if (active) effectiveAccent else wp.line,
                                    CircleShape,
                                )
                                .clickable { onSelectFilter(f) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = f.label,
                                color = if (active) effectiveAccent else wp.ink,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(wp.card)
                            .border(1.dp, wp.line, CircleShape)
                            .clickable(enabled = !state.busy) {
                                draftName = ""
                                confirmDialog = DriveConfirmDialogState.CreateFolderInput
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                tint = effectiveAccent,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "New Folder",
                                color = wp.ink,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }

                    if (inRoom) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(effectiveAccent.copy(alpha = 0.14f))
                                .border(1.dp, effectiveAccent.copy(alpha = 0.55f), CircleShape)
                                .clickable(enabled = !state.busy) {
                                    confirmDialog = DriveConfirmDialogState.BackupRoomConfirm
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "Back up Room",
                                color = effectiveAccent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }
                }

                // Breadcrumbs with auto-scroll to active deep folder + truncation
                if (state.searchQuery.isBlank() && state.filter != DriveFilter.RECENT) {
                    val crumbScroll = rememberScrollState()
                    LaunchedEffect(state.breadcrumbs.size, state.breadcrumbs.lastOrNull()?.id) {
                        crumbScroll.animateScrollTo(crumbScroll.maxValue)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(crumbScroll),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        state.breadcrumbs.forEachIndexed { idx, crumb ->
                            val isLast = idx == state.breadcrumbs.lastIndex
                            Text(
                                text = crumb.name,
                                color = if (isLast) wp.ink else effectiveAccent,
                                fontSize = 12.sp,
                                fontWeight = if (isLast) FontWeight.Bold else FontWeight.SemiBold,
                                fontFamily = FontFamily.SansSerif,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .widthIn(max = 160.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !isLast) { onNavigateBreadcrumb(idx) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                            if (!isLast) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = wp.muted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                if (!state.statusNotice.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(effectiveAccent.copy(alpha = 0.14f))
                            .border(1.dp, effectiveAccent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = state.statusNotice,
                            color = effectiveAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }

                if (!state.error.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(wp.danger.copy(alpha = if (dark) 0.16f else 0.10f))
                            .border(1.dp, wp.danger.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = state.error,
                            color = wp.danger,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                            fontFamily = FontFamily.SansSerif,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Retry",
                            color = effectiveAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRefresh)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }

                // Inline progress indicator whenever refreshing non-empty list
                AnimatedVisibility(visible = state.loading && state.files.isNotEmpty()) {
                    LinearProgressIndicator(
                        color = effectiveAccent,
                        trackColor = wp.line.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(2.dp)),
                    )
                }

                // Live file list
                when {
                    state.loading && state.files.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = effectiveAccent,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(30.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "Loading Google Drive…",
                                    color = wp.muted,
                                    fontSize = 12.5.sp,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                        }
                    }

                    state.files.isEmpty() -> {
                        val (emptyTitle, emptySub) = when {
                            state.searchQuery.isNotBlank() ->
                                "No Drive files match \"${state.searchQuery.trim()}\"" to
                                    "Try another filename or clear the filter."
                            state.filter == DriveFilter.RECENT ->
                                "No recent Google Drive files" to
                                    "Files you open or stream from Drive will show up here."
                            state.filter != DriveFilter.ALL ->
                                "No ${state.filter.label.lowercase()} files in this folder" to
                                    "Switch to All files to view other items here."
                            else ->
                                "This Drive folder is empty" to
                                    "Only live files from your Google Drive appear here."
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(wp.card)
                                .border(1.dp, wp.line, RoundedCornerShape(18.dp))
                                .padding(vertical = 28.dp, horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = emptyTitle,
                                    color = wp.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                    fontFamily = FontFamily.SansSerif,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = emptySub,
                                    color = wp.muted,
                                    fontSize = 11.5.sp,
                                    textAlign = TextAlign.Center,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(items = state.files, key = { it.id }) { file ->
                                DriveFileRow(
                                    file = file,
                                    inRoom = inRoom,
                                    busy = state.busy,
                                    accentColor = effectiveAccent,
                                    onClick = {
                                        if (file.isFolder) {
                                            onOpenFolder(file)
                                        } else if (file.isPlayableMedia) {
                                            onPlayFile(file)
                                            onDismiss()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Tap ⋮ for Rename, Share, or Trash options",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    },
                                    onPlay = {
                                        onPlayFile(file)
                                        onDismiss()
                                    },
                                    onQueue = { onQueueFile(file) },
                                    onShareToChat = {
                                        confirmDialog = DriveConfirmDialogState.ShareToChatChoice(file)
                                    },
                                    onRename = {
                                        draftName = file.name
                                        confirmDialog = DriveConfirmDialogState.RenameInput(file)
                                    },
                                    onSharePublic = {
                                        confirmDialog = DriveConfirmDialogState.SharePublicConfirm(file)
                                    },
                                    onCopyLink = {
                                        copyLink(
                                            context,
                                            GoogleDriveManager.shareWebUrl(file.id, file.webViewLink),
                                        )
                                    },
                                    onTrash = {
                                        confirmDialog = DriveConfirmDialogState.TrashConfirm(file)
                                    },
                                    onDeletePermanent = {
                                        confirmDialog = DriveConfirmDialogState.DeletePermanentConfirm(file)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    when (val dlg = confirmDialog) {
        DriveConfirmDialogState.CreateFolderInput -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Create Google Drive folder") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "This creates a new folder inside \"${state.breadcrumbs.lastOrNull()?.name ?: "My Drive"}\" in your Google Drive.",
                            fontSize = 12.5.sp,
                            color = wp.muted,
                        )
                        WaTextField(
                            value = draftName,
                            onValueChange = { draftName = it.take(120) },
                            placeholder = "Folder name",
                            dark = dark,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = draftName.trim().isNotBlank() && !state.busy,
                        onClick = {
                            val clean = draftName.trim()
                            confirmDialog = null
                            onCreateFolder(clean) { res ->
                                res.onFailure {
                                    Toast.makeText(context, it.message ?: "Failed to create folder", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    ) {
                        Text("Create Folder", color = effectiveAccent, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        DriveConfirmDialogState.BackupRoomConfirm -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Back up room to Google Drive?") },
                text = {
                    Text(
                        text = "This will upload a JSON backup of your active room chat history and current queue to your Google Drive folder \"${state.breadcrumbs.lastOrNull()?.name ?: "My Drive"}\".",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !state.busy,
                        onClick = {
                            confirmDialog = null
                            onBackupRoom { res ->
                                res.onSuccess {
                                    Toast.makeText(context, "Saved backup ${it.name}", Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    Toast.makeText(context, it.message ?: "Backup failed", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    ) {
                        Text("Upload Backup", color = effectiveAccent, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        DriveConfirmDialogState.DisconnectConfirm -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Disconnect Google Drive?") },
                text = {
                    Text(
                        text = "Clears the active Google Drive session token from memory. Your Drive files remain untouched, and you can reconnect anytime.",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDialog = null
                        onDisconnectDrive()
                    }) {
                        Text("Disconnect", color = wp.danger, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        is DriveConfirmDialogState.RenameInput -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Rename Drive item") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Confirm renaming \"${dlg.file.name}\" on Google Drive.",
                            fontSize = 12.5.sp,
                            color = wp.muted,
                        )
                        WaTextField(
                            value = draftName,
                            onValueChange = { draftName = it.take(120) },
                            placeholder = "New name",
                            dark = dark,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = draftName.trim().isNotBlank() && draftName.trim() != dlg.file.name && !state.busy,
                        onClick = {
                            val next = draftName.trim()
                            confirmDialog = null
                            onRenameFile(dlg.file, next) { res ->
                                res.onFailure {
                                    Toast.makeText(context, it.message ?: "Rename failed", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    ) {
                        Text("Confirm Rename", color = effectiveAccent, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        is DriveConfirmDialogState.SharePublicConfirm -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Enable public link viewing?") },
                text = {
                    Text(
                        text = "This updates Google Drive permissions on \"${dlg.file.name}\" so anyone with the link can view or stream it, and copies the link.",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDialog = null
                        onShareFilePublic(dlg.file) { res ->
                            res.onSuccess { link ->
                                copyLink(context, link)
                            }.onFailure {
                                Toast.makeText(context, it.message ?: "Couldn't update permissions", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Text("Allow & Copy Link", color = effectiveAccent, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        is DriveConfirmDialogState.ShareToChatChoice -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = {
                    Text(
                        text = "Share \"${dlg.file.name}\" to Room Chat?",
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = if (dlg.file.shared) {
                                "Post this Google Drive link into the Watch Party room chat."
                            } else {
                                "Choose whether to allow anyone with the link to view it on Google Drive before posting to room chat."
                            },
                            fontSize = 13.sp,
                            color = wp.muted,
                        )
                        if (!dlg.file.shared) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(effectiveAccent)
                                    .clickable {
                                        confirmDialog = null
                                        onShareFileToChat(dlg.file, true) { err ->
                                            if (err != null) Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                            else onDismiss()
                                        }
                                    }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Allow View & Send",
                                    color = effectiveAccent.onAccentInk(),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(wp.card)
                                    .border(1.dp, wp.line, RoundedCornerShape(12.dp))
                                    .clickable {
                                        confirmDialog = null
                                        onShareFileToChat(dlg.file, false) { err ->
                                            if (err != null) Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                            else onDismiss()
                                        }
                                    }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Send Private Link",
                                    color = wp.ink,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    if (dlg.file.shared) {
                        TextButton(onClick = {
                            confirmDialog = null
                            onShareFileToChat(dlg.file, false) { err ->
                                if (err != null) {
                                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                } else {
                                    onDismiss()
                                }
                            }
                        }) {
                            Text("Send Link to Chat", color = effectiveAccent, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        is DriveConfirmDialogState.TrashConfirm -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Move to Trash?") },
                text = {
                    Text(
                        text = "Move \"${dlg.file.name}\" to Google Drive Trash? You can still restore it from Google Drive later.",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDialog = null
                        onTrashFile(dlg.file) { res ->
                            res.onFailure {
                                Toast.makeText(context, it.message ?: "Failed to move to Trash", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Text("Move to Trash", color = wp.amber, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        is DriveConfirmDialogState.DeletePermanentConfirm -> {
            AlertDialog(
                onDismissRequest = { confirmDialog = null },
                shape = RoundedCornerShape(28.dp),
                containerColor = sheetContainerColor,
                titleContentColor = wp.ink,
                textContentColor = wp.ink,
                title = { Text("Delete permanently?") },
                text = {
                    Text(
                        text = "Are you sure you want to permanently delete \"${dlg.file.name}\" from Google Drive? This action cannot be undone.",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDialog = null
                        onDeleteFile(dlg.file) { res ->
                            res.onFailure {
                                Toast.makeText(context, it.message ?: "Delete failed", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Text("Delete Forever", color = wp.danger, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDialog = null }) {
                        Text("Cancel", color = wp.muted)
                    }
                },
            )
        }

        null -> Unit
    }
}

@Composable
private fun DriveConnectPanel(
    firebaseSignedIn: Boolean,
    connecting: Boolean,
    needsReauth: Boolean,
    error: String?,
    accentColor: Color,
    onConnect: () -> Unit,
) {
    val wp = LocalWpColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(wp.card)
            .border(1.dp, wp.line, RoundedCornerShape(20.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DriveTriangleLogo(size = 44.dp)
        Text(
            text = if (needsReauth) "Reconnect Google Drive" else "Connect your Google Drive",
            color = wp.ink,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            fontFamily = FontFamily.SansSerif,
        )
        Text(
            text = "Browse folders, stream personal videos or audio together in Watch Party rooms, share Drive links in chat, and back up room history.",
            color = wp.muted,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
            fontFamily = FontFamily.SansSerif,
        )

        if (!error.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(wp.danger.copy(alpha = if (wp.isDark) 0.16f else 0.10f))
                    .border(1.dp, wp.danger.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Text(
                    text = error,
                    color = wp.danger,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }

        // Official-style Google Sign-In button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .shadow(3.dp, RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White)
                .border(1.dp, Color(0xFFDADCE0), RoundedCornerShape(24.dp))
                .clickable(enabled = !connecting, onClick = onConnect)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (connecting) {
                CircularProgressIndicator(
                    color = Color(0xFF4285F4),
                    strokeWidth = 2.2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Connecting…",
                    color = Color(0xFF1F1F1F),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.SansSerif,
                )
            } else {
                GoogleGLogo(size = 20.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (firebaseSignedIn) "Sign in with Google for Drive" else "Sign in with Google",
                    color = Color(0xFF1F1F1F),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }

        Text(
            text = "Access tokens stay in memory during your session and are cleared automatically on sign-out.",
            color = accentColor.copy(alpha = 0.85f),
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            fontFamily = FontFamily.SansSerif,
        )
    }
}

@Composable
private fun DriveFileRow(
    file: DriveFileItem,
    inRoom: Boolean,
    busy: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onShareToChat: () -> Unit,
    onRename: () -> Unit,
    onSharePublic: () -> Unit,
    onCopyLink: () -> Unit,
    onTrash: () -> Unit,
    onDeletePermanent: () -> Unit,
) {
    val wp = LocalWpColors.current
    val dark = wp.isDark
    var menuExpanded by remember { mutableStateOf(false) }

    val typeBadgeText = remember(file) {
        when {
            file.isFolder -> "Folder"
            file.isVideoMedia -> "Video"
            file.isAudioMedia -> "Audio"
            file.mimeType.contains("pdf", true) -> "PDF"
            file.mimeType.contains("json", true) -> "JSON"
            file.mimeType.startsWith("image/", true) -> "Image"
            file.mimeType.startsWith("application/vnd.google-apps.", true) ->
                file.mimeType.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            else -> file.name.substringAfterLast('.', "File").uppercase().take(6)
        }
    }
    val sizeText = remember(file.sizeBytes) { GoogleDriveManager.formatBytes(file.sizeBytes) }
    val subLine = buildString {
        append(typeBadgeText)
        if (sizeText.isNotBlank()) append(" · $sizeText")
        if (file.shared) append(" · Shared")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .iosGlassSurface(RoundedCornerShape(16.dp), dark = dark)
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(
                    when {
                        file.isFolder -> Color(0xFFF4B400).copy(alpha = 0.16f)
                        file.isVideoMedia -> Color(0xFF4285F4).copy(alpha = 0.18f)
                        file.isAudioMedia -> accentColor.copy(alpha = 0.18f)
                        else -> wp.field
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (file.isFolder) {
                FolderCanvasIcon(size = 22.dp, tint = if (dark) Color(0xFFF4B400) else Color(0xFFB77900))
            } else {
                MediaFileCanvasIcon(
                    size = 22.dp,
                    tint = when {
                        file.isVideoMedia -> if (dark) Color(0xFF6BA5FF) else Color(0xFF1A5FD6)
                        file.isAudioMedia -> accentColor
                        else -> wp.muted
                    },
                    isPlayable = file.isPlayableMedia,
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                color = wp.ink,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.SansSerif,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subLine,
                color = wp.muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.SansSerif,
            )
        }

        if (file.isPlayableMedia) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accentColor)
                    .clickable(enabled = !busy, onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play from Drive",
                    tint = accentColor.onAccentInk(),
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(wp.field)
                    .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape)
                    .clickable(enabled = !busy, onClick = onQueue),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "Queue from Drive",
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else if (file.isFolder) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "Open folder",
                tint = wp.muted,
                modifier = Modifier.size(20.dp),
            )
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                enabled = !busy,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Drive item options",
                    tint = wp.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet,
            ) {
                if (file.isPlayableMedia) {
                    DropdownMenuItem(
                        text = { Text("Play in Watch Party", color = wp.ink) },
                        onClick = {
                            menuExpanded = false
                            onPlay()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Add to Queue", color = wp.ink) },
                        onClick = {
                            menuExpanded = false
                            onQueue()
                        },
                    )
                }
                if (inRoom) {
                    DropdownMenuItem(
                        text = { Text("Share Link in Room Chat", color = accentColor) },
                        onClick = {
                            menuExpanded = false
                            onShareToChat()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Copy Link", color = wp.ink) },
                    onClick = {
                        menuExpanded = false
                        onCopyLink()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Allow Anyone With Link", color = wp.ink) },
                    onClick = {
                        menuExpanded = false
                        onSharePublic()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Rename", color = wp.ink) },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Move to Trash", color = wp.amber) },
                    onClick = {
                        menuExpanded = false
                        onTrash()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete Permanently", color = wp.danger) },
                    onClick = {
                        menuExpanded = false
                        onDeletePermanent()
                    },
                )
            }
        }
    }
}

private fun copyLink(context: Context, link: String) {
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Google Drive Link", link))
        Toast.makeText(context, "Drive link copied", Toast.LENGTH_SHORT).show()
    } catch (_: Throwable) {
    }
}

@Composable
fun DriveTriangleLogo(size: Dp = 24.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        // Left teal/green ribbon
        val greenPath = Path().apply {
            moveTo(w * 0.36f, h * 0.10f)
            lineTo(w * 0.50f, h * 0.34f)
            lineTo(w * 0.22f, h * 0.84f)
            lineTo(w * 0.08f, h * 0.60f)
            close()
        }
        drawPath(greenPath, Color(0xFF0F9D58))

        // Top-right yellow ribbon
        val yellowPath = Path().apply {
            moveTo(w * 0.36f, h * 0.10f)
            lineTo(w * 0.64f, h * 0.10f)
            lineTo(w * 0.92f, h * 0.60f)
            lineTo(w * 0.64f, h * 0.60f)
            close()
        }
        drawPath(yellowPath, Color(0xFFF4B400))

        // Bottom blue ribbon
        val bluePath = Path().apply {
            moveTo(w * 0.34f, h * 0.60f)
            lineTo(w * 0.92f, h * 0.60f)
            lineTo(w * 0.78f, h * 0.84f)
            lineTo(w * 0.22f, h * 0.84f)
            close()
        }
        drawPath(bluePath, Color(0xFF4285F4))
    }
}

@Composable
fun GoogleGLogo(size: Dp = 20.dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val stroke = w * 0.20f
        val inset = stroke / 2f
        val arcSize = Size(w - stroke, w - stroke)
        val topLeft = Offset(inset, inset)

        // Red top-left arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = 205f,
            sweepAngle = 115f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Yellow left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 135f,
            sweepAngle = 70f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 40f,
            sweepAngle = 95f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        // Blue right arc + center bar
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -5f,
            sweepAngle = 50f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt),
        )
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(w * 0.52f, w * 0.50f),
            end = Offset(w - inset * 0.35f, w * 0.50f),
            strokeWidth = stroke * 0.92f,
            cap = StrokeCap.Butt,
        )
    }
}

@Composable
private fun FolderCanvasIcon(size: Dp, tint: Color) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.10f, h * 0.24f)
            lineTo(w * 0.40f, h * 0.24f)
            lineTo(w * 0.48f, h * 0.34f)
            lineTo(w * 0.90f, h * 0.34f)
            lineTo(w * 0.90f, h * 0.80f)
            lineTo(w * 0.10f, h * 0.80f)
            close()
        }
        drawPath(path, tint)
    }
}

@Composable
private fun MediaFileCanvasIcon(size: Dp, tint: Color, isPlayable: Boolean) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = tint.copy(alpha = 0.25f),
            topLeft = Offset(w * 0.16f, h * 0.10f),
            size = Size(w * 0.68f, h * 0.80f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.16f, h * 0.10f),
            size = Size(w * 0.68f, h * 0.80f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = Stroke(width = (w * 0.08f).coerceAtLeast(1.5f)),
        )
        if (isPlayable) {
            val tri = Path().apply {
                moveTo(w * 0.42f, h * 0.36f)
                lineTo(w * 0.66f, h * 0.50f)
                lineTo(w * 0.42f, h * 0.64f)
                close()
            }
            drawPath(tri, tint)
        } else {
            drawLine(
                color = tint,
                start = Offset(w * 0.32f, h * 0.42f),
                end = Offset(w * 0.68f, h * 0.42f),
                strokeWidth = (w * 0.08f).coerceAtLeast(1.5f),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = tint,
                start = Offset(w * 0.32f, h * 0.58f),
                end = Offset(w * 0.60f, h * 0.58f),
                strokeWidth = (w * 0.08f).coerceAtLeast(1.5f),
                cap = StrokeCap.Round,
            )
        }
    }
}
