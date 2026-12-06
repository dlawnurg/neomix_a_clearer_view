package com.neomix.ai.glasses.ui.screens

import android.content.Intent
import android.graphics.BitmapFactory
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.neomix.ai.glasses.MainUiState
import com.neomix.ai.glasses.ai.AiChatMessage
import com.neomix.ai.glasses.ai.AiConnectionState
import com.neomix.ai.glasses.ai.MessageRole
import com.neomix.ai.glasses.hardware.BleConnectionState
import com.neomix.ai.glasses.ui.theme.NeoColors

/**
 * Primary assistant screen combining glasses status, capture/recording shortcuts,
 * live AI conversation feed, and instant text/voice input.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeAiScreen(
    uiState: MainUiState,
    onCaptureAndAskAi: () -> Unit,
    onToggleMic: () -> Unit,
    onTakePhoto: () -> Unit,
    onToggleVideo: () -> Unit,
    onToggleAudioRecord: () -> Unit,
    onWifiSync: () -> Unit,
    onSendText: (String) -> Unit,
    onAnalyzePhoto: (ByteArray, String) -> Unit,
    onReconnectAi: () -> Unit,
    onStopAudio: () -> Unit,
    onClearChat: () -> Unit,
    onOpenDevicesTab: () -> Unit,
    onOpenAiSetupTab: () -> Unit = {}
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val bleConnected = uiState.glassesStatus.connectionState == BleConnectionState.CONNECTED

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // Glass Hero Status Card
        Card(
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, NeoColors.BorderSubtle),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenDevicesTab() }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                NeoColors.AccentCyan.copy(alpha = 0.08f),
                                NeoColors.AccentIndigo.copy(alpha = 0.06f),
                                Color.Transparent
                            )
                        )
                    )
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (bleConnected) NeoColors.AccentCyan.copy(alpha = 0.16f)
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                            ) {
                                Icon(
                                    imageVector = if (bleConnected) Icons.Default.BluetoothConnected else Icons.Default.BluetoothDisabled,
                                    contentDescription = null,
                                    tint = if (bleConnected) NeoColors.AccentCyan else NeoColors.TextMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = uiState.glassesStatus.deviceName.ifBlank { "Neomix - A Clearer View" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (bleConnected) NeoColors.StatusMint else NeoColors.TextMuted)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (bleConnected) {
                                            "Connected" + if (uiState.glassesStatus.firmwareVersion.isNotBlank()) {
                                                " • FW ${uiState.glassesStatus.firmwareVersion}"
                                            } else ""
                                        } else {
                                            uiState.glassesStatus.connectionState.name
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = NeoColors.TextMuted
                                    )
                                }
                            }
                        }

                        uiState.glassesStatus.batteryPercent?.let { pct ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, NeoColors.BorderSubtle)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (uiState.glassesStatus.isCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                                        contentDescription = null,
                                        tint = if (pct > 25) NeoColors.StatusMint else NeoColors.StatusCoral,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("$pct%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Headset,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = if (uiState.audioRoute.isGlassesAudioConnected) NeoColors.StatusMint else NeoColors.TextMuted
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = uiState.audioRoute.activeRouteLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = NeoColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = NeoColors.AccentCyan.copy(alpha = 0.14f),
                                modifier = Modifier.clickable { onOpenAiSetupTab() }
                            ) {
                                Text(
                                    text = uiState.settings.responseLanguage.ifBlank { "Auto" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NeoColors.AccentCyan,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = NeoColors.AccentIndigo.copy(alpha = 0.14f),
                                modifier = Modifier.clickable { onOpenAiSetupTab() }
                            ) {
                                Text(
                                    text = uiState.settings.aiProvider.name.replace("_", " "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NeoColors.AccentIndigo,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (bleConnected && !uiState.audioRoute.isGlassesAudioConnected) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = NeoColors.StatusAmber.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, NeoColors.StatusAmber.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Headset, contentDescription = null, tint = NeoColors.StatusAmber, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Glasses speaker not paired in Bluetooth yet — Tap here to pair ${uiState.glassesStatus.deviceName.ifBlank { "Neomix" }} for audio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NeoColors.StatusAmber
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Primary AI Actions + Compact 4-Tile Hardware Strip (No Hidden Horizontal Scroll!)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                onClick = onCaptureAndAskAi,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(vertical = 11.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Ask Vision", fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = onToggleMic,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(vertical = 11.dp),
                colors = if (uiState.isPhoneMicListening) {
                    ButtonDefaults.buttonColors(containerColor = NeoColors.StatusCoral)
                } else {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer)
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    if (uiState.isPhoneMicListening) Icons.Default.MicOff else Icons.Default.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (uiState.isPhoneMicListening) "Send Voice" else "Voice Talk", fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            CompactTileButton(
                icon = Icons.Default.CameraAlt,
                label = "Photo",
                active = false,
                onClick = onTakePhoto,
                modifier = Modifier.weight(1f)
            )
            CompactTileButton(
                icon = Icons.Default.Videocam,
                label = if (uiState.isVideoRecording) "Stop Vid" else "Video",
                active = uiState.isVideoRecording,
                onClick = onToggleVideo,
                modifier = Modifier.weight(1f)
            )
            CompactTileButton(
                icon = Icons.Default.GraphicEq,
                label = if (uiState.isAudioRecording) "Stop Rec" else "Memo",
                active = uiState.isAudioRecording,
                onClick = onToggleAudioRecord,
                modifier = Modifier.weight(1f)
            )
            CompactTileButton(
                icon = Icons.Default.Wifi,
                label = "Sync",
                active = false,
                onClick = onWifiSync,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(8.dp))

        // Compact AI Live Session Bar
        val aiColor = when (uiState.aiState) {
            AiConnectionState.READY, AiConnectionState.SPEAKING -> NeoColors.StatusMint
            AiConnectionState.LISTENING, AiConnectionState.THINKING -> NeoColors.AccentCyan
            AiConnectionState.ERROR -> NeoColors.StatusCoral
            else -> NeoColors.TextMuted
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, NeoColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(aiColor)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "AI ${uiState.aiState.name}",
                            style = MaterialTheme.typography.labelLarge,
                            color = aiColor,
                            fontWeight = FontWeight.SemiBold
                        )
                        uiState.aiDetail?.let { detail ->
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = NeoColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = onStopAudio, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop AI Audio", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onReconnectAi, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reconnect AI", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onClearChat, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Chat", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Conversation Feed
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (uiState.messages.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, NeoColors.BorderSubtle),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 18.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(20.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = NeoColors.AccentCyan,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = "Ready for Voice & Vision",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Say \"Hey Neo\" into your glasses, tap Ask Vision to see through your glasses, or snap a Photo to auto-download & hear what is in front of you.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = NeoColors.TextMuted,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            items(uiState.messages, key = { it.id }) { msg ->
                ChatBubble(
                    message = msg,
                    onAskAboutPhoto = { bytes ->
                        onAnalyzePhoto(bytes, "Describe what is in this image and point out key details.")
                    }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Pill Composer Bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text("Ask AI or follow up on photo...") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = NeoColors.AccentCyan,
                    unfocusedBorderColor = NeoColors.BorderSubtle
                ),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    val text = inputText.trim()
                    if (text.isNotEmpty()) {
                        onSendText(text)
                        inputText = ""
                    }
                },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = NeoColors.AccentCyan,
                    contentColor = Color(0xFF052033)
                ),
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
        }
    }
}

@Composable
private fun CompactTileButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (active) NeoColors.StatusCoral.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (active) NeoColors.StatusCoral else NeoColors.BorderSubtle),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) NeoColors.StatusCoral else NeoColors.AccentCyan,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ChatBubble(
    message: AiChatMessage,
    onAskAboutPhoto: (ByteArray) -> Unit
) {
    val isUser = message.role == MessageRole.USER
    val isSystem = message.role == MessageRole.SYSTEM
    val containerColor = when {
        isUser -> MaterialTheme.colorScheme.primaryContainer
        isSystem -> MaterialTheme.colorScheme.surfaceVariant
        else -> MaterialTheme.colorScheme.surface
    }
    val bubbleShape = when {
        isUser -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp)
        isSystem -> RoundedCornerShape(14.dp)
        else -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 18.dp)
    }

    Row(
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            color = containerColor,
            shape = bubbleShape,
            border = BorderStroke(1.dp, if (isUser) NeoColors.AccentCyan.copy(alpha = 0.28f) else NeoColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth(if (isSystem) 1f else 0.90f)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = when (message.role) {
                        MessageRole.USER -> "You • Glasses"
                        MessageRole.ASSISTANT -> "NeoMix AI"
                        MessageRole.SYSTEM -> "Status"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) NeoColors.AccentCyan else NeoColors.AccentIndigo,
                    fontWeight = FontWeight.SemiBold
                )

                val img = message.imageBytes
                if (img != null) {
                    val bitmap = remember(img) { BitmapFactory.decodeByteArray(img, 0, img.size) }
                    if (bitmap != null) {
                        Spacer(Modifier.height(6.dp))
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "Glasses photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(185.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                        if (isSystem) {
                            Spacer(Modifier.height(6.dp))
                            AssistChip(
                                onClick = { onAskAboutPhoto(img) },
                                label = { Text("Ask AI about this photo") },
                                leadingIcon = {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            )
                        }
                    }
                }

                if (message.text.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}
