package com.watchparty.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val HOME_LIVE_TTL_MS = 90_000L

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun HomeScreen(vm: MainViewModel) {
    var name by remember { mutableStateOf(vm.savedName) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val googleAccount by vm.googleAccount.collectAsState()
    val savedFriends by vm.savedFriends.collectAsState()

    // Lightweight local 15s tick so "In room now" badges expire automatically with zero Firestore reads.
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    LaunchedEffect(googleAccount.signedIn, googleAccount.displayName) {
        if (name.isBlank() && googleAccount.displayName.isNotBlank()) {
            name = googleAccount.displayName.take(24)
            vm.updateDisplayName(name)
        }
    }

    SystemBars(light = true, color = Wa.LightBg)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Wa.LightBg)
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(bottom = 26.dp),
    ) {
        HomeHeader()
        HomeHeroCard()

        Spacer(Modifier.height(16.dp))

        NameCard(
            name = name,
            onNameChange = {
                val clean = it.take(24)
                name = clean
                vm.updateDisplayName(clean)
            },
        )

        Spacer(Modifier.height(12.dp))
        if (googleAccount.configured) {
            GoogleSyncCard(
                account = googleAccount,
                friends = savedFriends,
                nowMs = nowMs,
                displayName = name,
                onSignIn = { activity ->
                    vm.signInWithGoogle(activity) { googleName ->
                        if (name.isBlank()) {
                            name = googleName
                            vm.updateDisplayName(googleName)
                        }
                    }
                },
                onSignOut = { activity -> vm.signOutGoogle(activity) },
                onClearError = { vm.clearGoogleError() },
                onJoinSelfRoom = { vm.joinGoogleSelfRoom(name) },
                onAddFriend = { email, onDone -> vm.addGoogleFriend(email, onDone = onDone) },
                onJoinFriend = { friend -> vm.joinGoogleFriendRoom(friend, name) },
                onRemoveFriend = { friendId -> vm.removeGoogleFriend(friendId) },
            )
        } else {
            SectionCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                padding = 16.dp,
            ) {
                SectionLabel("Google sync")
                Spacer(Modifier.height(8.dp))
                Text(
                    text = googleAccount.error ?: "Google Sync config load nahi hui. App dobara open karo.",
                    color = Wa.Red,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        HomeTrustStrip()
        Spacer(Modifier.height(20.dp))

        Text(
            text = "Google se login karo, dost ka Gmail jodo aur bina room code ke saath dekho.",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            color = Wa.Hint,
            fontSize = 10.5.sp,
            textAlign = TextAlign.Center,
            lineHeight = 15.sp,
        )
    }
}

@Composable
private fun HomeHeader() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Wa.Green, Wa.GreenDark))),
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
        Column(Modifier.weight(1f)) {
            Text(
                text = "Watch Party",
                style = MaterialTheme.typography.headlineLarge,
                color = Wa.GreenDark,
                fontWeight = FontWeight.Bold,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusDot(online = true, size = 7.dp)
                Text(
                    text = "Private • 2 log • YouTube sync",
                    color = Wa.Muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Wa.LightCard)
                .border(1.dp, Wa.LightLine, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = "Private room",
                tint = Wa.GreenDark,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun HomeHeroCard() {
    Box(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF0E4A3F), Color(0xFF0B2B26), Color(0xFF0B141A)),
                ),
            )
            .drawBehind {
                drawCircle(
                    color = Wa.Green.copy(alpha = 0.14f),
                    radius = size.width * 0.46f,
                    center = Offset(size.width * 0.94f, size.height * 0.02f),
                )
                drawCircle(
                    color = Wa.Green.copy(alpha = 0.08f),
                    radius = size.width * 0.34f,
                    center = Offset(size.width * 0.86f, size.height * 0.34f),
                )
            }
            .padding(22.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(Wa.Green, Color(0xFF2DD4BF)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.width(13.dp))
                Column {
                    Text(
                        text = "PRIVATE MOVIE NIGHT",
                        color = Color(0xFF7FF0D1),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.3.sp,
                    )
                    Text(
                        text = "Saath dekho, bilkul sync",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = "Ek phone par YouTube song ya video play karo — doosre phone par bhi wahi chalega. Google se login karo aur 1-tap connect karo.",
                color = Color(0xFFD3E8E2),
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeaturePill("Play / pause sync", Icons.Filled.PlayArrow)
                FeaturePill("Chat", Icons.Filled.Send)
            }
        }
    }
}

@Composable
private fun NameCard(name: String, onNameChange: (String) -> Unit) {
    val focusManager = LocalFocusManager.current
    SectionCard(
        modifier = Modifier.padding(horizontal = 16.dp),
        padding = 16.dp,
    ) {
        SectionLabel("Tumhara naam")
        Spacer(Modifier.height(9.dp))
        WaTextField(
            value = name,
            onValueChange = onNameChange,
            placeholder = "e.g. Farid",
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            leading = {
                Icon(
                    Icons.Filled.Person,
                    contentDescription = null,
                    tint = Wa.GreenDark,
                    modifier = Modifier.size(19.dp),
                )
            },
        )
    }
}

@Composable
private fun GoogleSyncCard(
    account: GoogleAccountState,
    friends: List<SavedFriendPair>,
    nowMs: Long,
    displayName: String,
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
        padding = 16.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SectionLabel("Google sync")
            Text(
                text = if (account.signedIn) "Connected" else "Bina room code",
                color = Wa.GreenDark,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Spacer(Modifier.height(8.dp))

        if (!account.signedIn) {
            Text(
                text = "Dono apne Google account se login karo — ek baar dost ka Gmail jodo, fir bina room code ke 1-tap me sync karo.",
                color = Wa.Muted,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
            Spacer(Modifier.height(12.dp))
            GradientButton(
                text = if (account.loading) "Signing in…" else "Google se login karo",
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
                color = Wa.Red,
                fontSize = 11.sp,
                lineHeight = 15.sp,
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

    fun submitFriend() {
        if (savingFriend || !friendEmail.contains("@")) return
        savingFriend = true
        focusManager.clearFocus()
        onAddFriend(friendEmail) { err ->
            savingFriend = false
            if (err == null) {
                friendEmail = ""
                Toast.makeText(context, "Dost jod diya — dono phone par dikh jayega", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Wa.LightCard)
            .border(1.dp, Wa.LightLine, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(online = true, size = 8.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = displayName.ifBlank { account.displayName.ifBlank { "Signed in" } },
                color = Wa.Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = account.email,
                color = Wa.Muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Sign out",
            color = Wa.Red,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onSignOut)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }

    Spacer(Modifier.height(12.dp))

    SectionLabel("Dost ke saath sync (alag Gmail)")
    Spacer(Modifier.height(8.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        WaTextField(
            value = friendEmail,
            onValueChange = { friendEmail = it.take(160) },
            placeholder = "dost@gmail.com",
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
                    tint = Wa.GreenDark,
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
                val isLiveInRoom = friend.friendActiveAtMs > 0L &&
                    (nowMs - friend.friendActiveAtMs) < HOME_LIVE_TTL_MS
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
        text = "Sirf ek phone par dost ka Gmail jodo — doosre phone par apne aap aa jayega, fir dono 'Join' dabao.",
        color = Wa.Muted,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
    )

    Spacer(Modifier.height(12.dp))
    HorizontalDivider(color = Wa.LightLine)
    Spacer(Modifier.height(10.dp))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Wa.LightCard)
            .border(1.dp, Wa.LightLine, RoundedCornerShape(12.dp))
            .clickable(enabled = account.selfRoomCode.isNotBlank(), onClick = onJoinSelfRoom)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = Wa.GreenDark,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "Same Gmail room kholo",
                color = Wa.Ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Sirf tab jab dono phones me ek hi Gmail login ho",
                color = Wa.Muted,
                fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun FriendPairRow(
    friend: SavedFriendPair,
    isLiveInRoom: Boolean,
    onJoin: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isLiveInRoom) Wa.Mint else Wa.LightCard)
            .border(
                1.dp,
                if (isLiveInRoom) Wa.Green.copy(alpha = 0.55f) else Wa.LightLine,
                RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = friend.friendLabel,
                    color = Wa.Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isLiveInRoom) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Wa.Green.copy(alpha = 0.16f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusDot(online = true, size = 6.dp)
                        Text(
                            text = "In room",
                            color = Wa.GreenDark,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
            Text(
                text = friend.friendEmail,
                color = Wa.Muted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        GradientButton(
            text = "Join",
            enabled = true,
            onClick = onJoin,
            modifier = Modifier.width(72.dp),
            height = 38.dp,
        )
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Remove friend",
                tint = Wa.Hint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun HomeTrustStrip() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MiniFeature(
            title = "Google sync",
            subtitle = "1-tap connect",
            icon = Icons.Filled.Person,
            modifier = Modifier.weight(1f),
        )
        MiniFeature(
            title = "Free",
            subtitle = "Card nahi",
            icon = Icons.Filled.CheckCircle,
            modifier = Modifier.weight(1f),
        )
        MiniFeature(
            title = "Private",
            subtitle = "Sirf 2 log",
            icon = Icons.Filled.Lock,
            modifier = Modifier.weight(1f),
        )
    }
}
