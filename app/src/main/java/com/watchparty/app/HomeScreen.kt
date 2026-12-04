package com.watchparty.app

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import android.widget.Toast

@Composable
fun HomeScreen(vm: MainViewModel) {
    var name by remember { mutableStateOf(vm.savedName) }
    var code by remember { mutableStateOf("") }
    var deviceIdInput by remember { mutableStateOf("") }

    val canCreate = name.isNotBlank()
    val canJoin = name.isNotBlank() && code.length == 6

    SystemBars(light = true, color = Wa.LightBg)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Wa.LightBg)
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(bottom = 26.dp),
    ) {
        // ---- WhatsApp/DuoCall-style header ---------------------------------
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

        // ---- Hero card (DuoCall call-screen vibe) --------------------------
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
                    text = "Ek phone par YouTube song ya video play karo — doosre phone par bhi wahi chalega. Room code share karo, bas.",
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

        Spacer(Modifier.height(16.dp))

        // ---- Your name -----------------------------------------------------
        SectionCard(
            modifier = Modifier.padding(horizontal = 16.dp),
            padding = 16.dp,
        ) {
            SectionLabel("Tumhara naam")
            Spacer(Modifier.height(9.dp))
            WaTextField(
                value = name,
                onValueChange = { name = it.take(24) },
                placeholder = "e.g. Farid",
                modifier = Modifier.fillMaxWidth(),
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

        Spacer(Modifier.height(12.dp))

        // ---- Your device ID (share this with friend) -----------------------
        val clipboard = LocalClipboardManager.current
        val context = LocalContext.current
        SectionCard(
            modifier = Modifier.padding(horizontal = 16.dp),
            padding = 16.dp,
        ) {
            SectionLabel("Aapka device ID")
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Wa.LightCard)
                        .border(BorderStroke(1.dp, Wa.LightLine), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = vm.deviceId,
                        color = Wa.Ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Brush.linearGradient(listOf(Wa.Green, Wa.GreenDark)))
                        .clickable {
                            clipboard.setText(AnnotatedString(vm.deviceId))
                            Toast.makeText(context, "Device ID copied", Toast.LENGTH_SHORT).show()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Copy",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            GradientButton(
                text = "Is Device ID se room kholo",
                enabled = canCreate,
                onClick = { vm.joinByDeviceId(vm.deviceId, name) },
                modifier = Modifier.fillMaxWidth(),
                height = 46.dp,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Is ID ko dost ko bhejo — woh isse join kar sakta hai.",
                color = Wa.Muted,
                fontSize = 10.5.sp,
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---- Create room ---------------------------------------------------
        GradientButton(
            text = "Naya room banao",
            enabled = canCreate,
            onClick = { vm.createRoom(name) },
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth(),
            leadingIcon = Icons.Filled.Add,
        )

        // ---- Divider -------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HorizontalDivider(Modifier.weight(1f), color = Color(0xFFDDE3E7))
            Text(
                text = "YA CODE SE JOIN",
                modifier = Modifier.padding(horizontal = 10.dp),
                color = Wa.Hint,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
            HorizontalDivider(Modifier.weight(1f), color = Color(0xFFDDE3E7))
        }

        // ---- Join room -----------------------------------------------------
        SectionCard(
            modifier = Modifier.padding(horizontal = 16.dp),
            padding = 16.dp,
        ) {
            SectionLabel("Dost ka room code")
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                WaTextField(
                    value = code,
                    onValueChange = { value ->
                        code = value.uppercase().filter { it.isLetterOrDigit() }.take(6)
                    },
                    placeholder = "ABC123",
                    modifier = Modifier.weight(1f),
                    height = 56.dp,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                    ),
                    leading = {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = null,
                            tint = Wa.GreenDark,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = Wa.Ink,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.5.sp,
                    ),
                )
                Spacer(Modifier.width(10.dp))
                GradientButton(
                    text = "Join",
                    enabled = canJoin,
                    onClick = { vm.joinRoom(code, name) },
                    modifier = Modifier.width(94.dp),
                    height = 56.dp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Dost ne jo 6-character code bheja hai, wahi daalo.",
                color = Wa.Muted,
                fontSize = 10.5.sp,
            )
        }

        // ---- Join by device ID --------------------------------------------
        SectionCard(
            modifier = Modifier.padding(horizontal = 16.dp),
            padding = 16.dp,
        ) {
            SectionLabel("Device ID se join")
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                WaTextField(
                    value = deviceIdInput,
                    onValueChange = { deviceIdInput = it.uppercase().filter { it.isLetterOrDigit() }.take(16) },
                    placeholder = "ABCD1234",
                    modifier = Modifier.weight(1f),
                    height = 56.dp,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                    ),
                    leading = {
                        Icon(
                            Icons.Filled.Person,
                            contentDescription = null,
                            tint = Wa.GreenDark,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = Wa.Ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                    ),
                )
                Spacer(Modifier.width(10.dp))
                GradientButton(
                    text = "Join",
                    enabled = name.isNotBlank() && deviceIdInput.length >= 4,
                    onClick = { vm.joinByDeviceId(deviceIdInput, name) },
                    modifier = Modifier.width(94.dp),
                    height = 56.dp,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Dost ne apna jo device ID bheja hai, wahi daalo.",
                color = Wa.Muted,
                fontSize = 10.5.sp,
            )
        }

        Spacer(Modifier.height(16.dp))

        // ---- Trust strip ---------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MiniFeature(
                title = "No account",
                subtitle = "OTP nahi",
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

        Spacer(Modifier.height(20.dp))
        Text(
            text = "Room code hi invite hai — sirf usi ko bhejo jo saath dekhna chahta hai.",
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
