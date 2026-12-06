package com.neomix.ai.glasses.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.neomix.ai.glasses.MainUiState
import com.neomix.ai.glasses.data.AiProviderType
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.data.AudioOutputPreference
import com.neomix.ai.glasses.hardware.BleConnectionState
import com.neomix.ai.glasses.hardware.S1BleProtocol
import com.neomix.ai.glasses.ui.theme.NeoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassesControlScreen(
    uiState: MainUiState,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (String, String) -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
    onSendCommand: (String) -> Unit,
    onTakePhoto: () -> Unit,
    onCaptureAiPhoto: () -> Unit,
    onToggleVideo: () -> Unit,
    onToggleAudioRecord: () -> Unit,
    onSyncClock: () -> Unit,
    onDisconnectWifi: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    val st = uiState.glassesStatus
    val context = LocalContext.current
    val isConnected = st.connectionState == BleConnectionState.CONNECTED
    val gestureActions = listOf("30", "31", "32", "33", "34")

    fun nextGestureAction(current: String): String {
        val idx = gestureActions.indexOf(current)
        return gestureActions[(idx + 1) % gestureActions.size]
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(14.dp)
    ) {
        // 1. BLE Connection & Live Telemetry Card
        item {
            SectionCard(title = "Glasses Hub") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = st.deviceName.ifBlank { "No S1 Glasses Paired" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (st.deviceAddress.isNotBlank()) {
                            Text(st.deviceAddress, style = MaterialTheme.typography.bodySmall, color = NeoColors.TextMuted)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = (if (isConnected) NeoColors.StatusMint else NeoColors.TextMuted).copy(alpha = 0.14f)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (isConnected) NeoColors.StatusMint else NeoColors.TextMuted)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = st.connectionState.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isConnected) NeoColors.StatusMint else NeoColors.TextMuted,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    st.batteryPercent?.let { pct ->
                        TelemetryBadge(
                            icon = if (st.isCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                            text = "$pct%" + if (st.isCharging) " Charging" else ""
                        )
                    }
                    if (st.firmwareVersion.isNotBlank()) {
                        TelemetryBadge(text = "FW ${st.firmwareVersion}")
                    }
                    TelemetryBadge(text = "Media: ${st.thumbnailCount}")
                    if (st.wifiSsid.isNotBlank()) {
                        TelemetryBadge(text = "P2P: ${st.wifiSsid}")
                    }
                }

                st.lastSensorAlert?.let { alert ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = NeoColors.StatusAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, NeoColors.StatusAmber.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = alert,
                            style = MaterialTheme.typography.bodySmall,
                            color = NeoColors.StatusAmber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                st.lastError?.let {
                    Text(it, color = NeoColors.StatusCoral, style = MaterialTheme.typography.bodySmall)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    val isScanning = st.connectionState == BleConnectionState.SCANNING
                    Button(
                        onClick = if (isScanning) onStopScan else onStartScan,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isScanning) "Stop Scan" else "Scan")
                    }
                    if (isConnected) {
                        OutlinedButton(onClick = onDisconnect, modifier = Modifier.weight(1f)) { Text("Disconnect") }
                    } else if (uiState.settings.pairedDeviceAddress.isNotBlank()) {
                        FilledTonalButton(
                            onClick = { onConnect(uiState.settings.pairedDeviceAddress, uiState.settings.pairedDeviceName) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Reconnect") }
                    }
                }

                if (isConnected && !uiState.audioRoute.isGlassesAudioConnected) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = NeoColors.StatusAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, NeoColors.StatusAmber.copy(alpha = 0.4f)),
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
                        Text(
                            text = "Speaker audio not paired yet (needed after factory reset). Tap to open Bluetooth Settings & pair '${st.deviceName.ifBlank { "Neomix" }}'.",
                            style = MaterialTheme.typography.bodySmall,
                            color = NeoColors.StatusAmber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                if (isConnected) {
                    FilledTonalButton(
                        onClick = onSyncClock,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.AccessTime, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync Phone Time to Glasses")
                    }
                }

                if (uiState.settings.pairedDeviceAddress.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Auto-reconnect on launch", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = uiState.settings.autoReconnect,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(autoReconnect = checked) } }
                        )
                    }
                    OutlinedButton(onClick = onForget, modifier = Modifier.fillMaxWidth()) { Text("Forget Saved Glasses") }
                }
            }
        }

        if (uiState.scannedDevices.isNotEmpty()) {
            val neomixMatches = uiState.scannedDevices.filter {
                it.hasS1Service || it.name.contains("Neomix", ignoreCase = true)
            }
            val otherDevices = uiState.scannedDevices.filterNot { dev -> neomixMatches.any { it.address == dev.address } }

            if (neomixMatches.isNotEmpty()) {
                item {
                    var showOtherDevices by remember { mutableStateOf(false) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Smart Glasses Found — Is this your device?",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = NeoColors.AccentCyan
                        )
                        neomixMatches.forEach { dev ->
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.5.dp, NeoColors.AccentCyan.copy(alpha = 0.6f)),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(dev.name, fontWeight = FontWeight.Bold)
                                        Text(
                                            "${dev.address} • ${dev.rssi} dBm • Smart Glasses Match",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = NeoColors.AccentCyan
                                        )
                                    }
                                    Button(onClick = { onConnect(dev.address, dev.name) }) {
                                        Text("Yes, Connect")
                                    }
                                }
                            }
                        }
                        if (otherDevices.isNotEmpty()) {
                            TextButton(onClick = { showOtherDevices = !showOtherDevices }) {
                                Text(
                                    if (showOtherDevices) "Hide Other Bluetooth Devices (${otherDevices.size})"
                                    else "Not yours? Show Other Bluetooth Devices (${otherDevices.size})"
                                )
                            }
                            if (showOtherDevices) {
                                otherDevices.forEach { dev ->
                                    Card(
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, NeoColors.BorderSubtle),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onConnect(dev.address, dev.name) }
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp)
                                        ) {
                                            Column {
                                                Text(dev.name, fontWeight = FontWeight.SemiBold)
                                                Text(
                                                    "${dev.address} • ${dev.rssi} dBm",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = NeoColors.TextMuted
                                                )
                                            }
                                            Text("Connect", color = NeoColors.AccentCyan, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    Text("Discovered Nearby Devices", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                }
                items(uiState.scannedDevices, key = { it.address }) { dev ->
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, NeoColors.BorderSubtle),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onConnect(dev.address, dev.name) }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp)
                        ) {
                            Column {
                                Text(dev.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${dev.address} • ${dev.rssi} dBm",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NeoColors.TextMuted
                                )
                            }
                            Text("Connect", color = NeoColors.AccentCyan, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 2. Remote Camera, Audio Memo & Media Controls
        item {
            SectionCard(title = "Remote Capture & Audio Deck") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = onTakePhoto, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Take Photo")
                    }
                    FilledTonalButton(onClick = onCaptureAiPhoto, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("AI Snap")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = onToggleVideo,
                        colors = if (uiState.isVideoRecording) ButtonDefaults.filledTonalButtonColors(containerColor = NeoColors.StatusCoral.copy(alpha = 0.28f)) else ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (uiState.isVideoRecording) "Stop Video" else "Start Video")
                    }
                    FilledTonalButton(
                        onClick = onToggleAudioRecord,
                        colors = if (uiState.isAudioRecording) ButtonDefaults.filledTonalButtonColors(containerColor = NeoColors.StatusCoral.copy(alpha = 0.28f)) else ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (uiState.isAudioRecording) "Stop Memo" else "Voice Memo")
                    }
                }

                Text("Glasses Playback & Call Remote", style = MaterialTheme.typography.labelMedium, color = NeoColors.TextMuted)
                Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                    IconButton(onClick = { onSendCommand(S1BleProtocol.Commands.MEDIA_VOL_DOWN) }) {
                        Icon(Icons.AutoMirrored.Filled.VolumeDown, contentDescription = "Volume Down")
                    }
                    IconButton(onClick = { onSendCommand(S1BleProtocol.Commands.MEDIA_PREV_TRACK) }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous Track")
                    }
                    IconButton(onClick = { onSendCommand(S1BleProtocol.Commands.MEDIA_PLAY) }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Play Music")
                    }
                    IconButton(onClick = { onSendCommand(S1BleProtocol.Commands.MEDIA_PAUSE) }) {
                        Icon(Icons.Default.Pause, contentDescription = "Pause Music")
                    }
                    IconButton(onClick = { onSendCommand(S1BleProtocol.Commands.MEDIA_NEXT_TRACK) }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next Track")
                    }
                    IconButton(onClick = { onSendCommand(S1BleProtocol.Commands.MEDIA_VOL_UP) }) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Volume Up")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { onSendCommand(S1BleProtocol.Commands.CALL_ANSWER) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(16.dp), tint = NeoColors.StatusMint)
                        Spacer(Modifier.width(6.dp))
                        Text("Answer Call")
                    }
                    OutlinedButton(onClick = { onSendCommand(S1BleProtocol.Commands.CALL_HANG_UP) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.CallEnd, contentDescription = null, modifier = Modifier.size(16.dp), tint = NeoColors.StatusCoral)
                        Spacer(Modifier.width(6.dp))
                        Text("Hang Up")
                    }
                }
            }
        }

        // 3. Smart Sensors & Wellness Features
        item {
            SectionCard(title = "Sensors & Health Safety", icon = Icons.Default.Sensors) {
                SensorSwitchRow(
                    title = "Wear Detection Sensor",
                    subtitle = "When ON, taking off glasses pauses physical shutter/touch buttons; turn OFF to shoot in hand",
                    checked = st.wearCheckEnabled,
                    onCheckedChange = { on ->
                        onSendCommand(if (on) S1BleProtocol.Commands.WEAR_CHECK_ON else S1BleProtocol.Commands.WEAR_CHECK_OFF)
                    }
                )
                SensorSwitchRow(
                    title = "Voice Wake (\"Hey Neo\")",
                    subtitle = "Hands-free glasses microphone wake word",
                    checked = st.voiceWakeEnabled,
                    onCheckedChange = { on ->
                        onSendCommand(if (on) S1BleProtocol.Commands.VOICE_WAKE_ON else S1BleProtocol.Commands.VOICE_WAKE_OFF)
                    }
                )
                SensorSwitchRow(
                    title = "Triple-Tap Touchpad Starts Voice Memo",
                    subtitle = "Triple-tap right temple touchpad (Bluetooth Previous/Next Track) to start/stop WAV memo. Shutter button presses stay camera-only in firmware.",
                    checked = uiState.settings.tripleTapStartsMemo,
                    onCheckedChange = { c -> onUpdateSettings { it.copy(tripleTapStartsMemo = c) } }
                )
                SensorSwitchRow(
                    title = "Head-Shake Detection",
                    subtitle = "Trigger shake sensor alerts from glasses IMU",
                    checked = st.shakeDetectEnabled,
                    onCheckedChange = { on ->
                        onSendCommand(if (on) S1BleProtocol.Commands.SHAKE_DETECT_ON else S1BleProtocol.Commands.SHAKE_DETECT_OFF)
                    }
                )
                SensorSwitchRow(
                    title = "Fall Detection Sensor",
                    subtitle = "Detect sudden falls and notify companion app",
                    checked = st.fallDetectEnabled,
                    onCheckedChange = { on ->
                        onSendCommand(if (on) S1BleProtocol.Commands.FALL_DETECT_ON else S1BleProtocol.Commands.FALL_DETECT_OFF)
                    }
                )

                Text("Sedentary Reminder Interval", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Off" to S1BleProtocol.Commands.SEDENTARY_OFF,
                        "30min" to S1BleProtocol.Commands.SEDENTARY_30M,
                        "1h" to S1BleProtocol.Commands.SEDENTARY_1H,
                        "2h" to S1BleProtocol.Commands.SEDENTARY_2H
                    ).forEach { (label, cmd) ->
                        FilterChip(
                            selected = st.sedentaryLabel == label,
                            onClick = { onSendCommand(cmd) },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = NeoColors.AccentCyan.copy(alpha = 0.22f))
                        )
                    }
                }
            }
        }

        // 4. Camera, Video & LED Indicator Settings
        item {
            SectionCard(title = "Camera & LED Settings") {
                Text("Indicator LED Brightness", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Low" to ("30" to S1BleProtocol.Commands.LED_OFF),
                        "Medium" to ("31" to S1BleProtocol.Commands.LED_LOW),
                        "High" to ("32" to S1BleProtocol.Commands.LED_HIGH)
                    ).forEach { (label, pair) ->
                        FilterChip(
                            selected = st.ledLevel == pair.first,
                            onClick = { onSendCommand(pair.second) },
                            label = { Text(label) }
                        )
                    }
                }

                Text("Video Clip Duration", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "1min" to S1BleProtocol.Commands.VIDEO_DURATION_1M,
                        "3min" to S1BleProtocol.Commands.VIDEO_DURATION_3M,
                        "5min" to S1BleProtocol.Commands.VIDEO_DURATION_5M,
                        "9min" to S1BleProtocol.Commands.VIDEO_DURATION_9M,
                        "15min" to S1BleProtocol.Commands.VIDEO_DURATION_15M
                    ).forEach { (label, cmd) ->
                        FilterChip(
                            selected = st.videoDurationLabel == label,
                            onClick = { onSendCommand(cmd) },
                            label = { Text(label) }
                        )
                    }
                }

                Text("Video Aspect Ratio & Mode", style = MaterialTheme.typography.labelLarge)
                Text(
                    "Sets video framing (9:16 vertical or 3:4) and stabilization. Photos capture in the glasses' native portrait sensor orientation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NeoColors.TextMuted
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "9:16 Standard" to S1BleProtocol.Commands.VIDEO_RATIO_9_16_STANDARD,
                        "9:16 Sport" to S1BleProtocol.Commands.VIDEO_RATIO_9_16_SPORT,
                        "3:4 Standard" to S1BleProtocol.Commands.VIDEO_RATIO_3_4_STANDARD,
                        "3:4 Sport" to S1BleProtocol.Commands.VIDEO_RATIO_3_4_SPORT
                    ).forEach { (label, cmd) ->
                        FilterChip(
                            selected = st.videoFormatLabel == label,
                            onClick = { onSendCommand(cmd) },
                            label = { Text(label) }
                        )
                    }
                }

                Text("Burst Photo Count", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        1 to S1BleProtocol.Commands.BURST_COUNT_1,
                        2 to S1BleProtocol.Commands.BURST_COUNT_2,
                        3 to S1BleProtocol.Commands.BURST_COUNT_3,
                        4 to S1BleProtocol.Commands.BURST_COUNT_4,
                        5 to S1BleProtocol.Commands.BURST_COUNT_5
                    ).forEach { (cnt, cmd) ->
                        FilterChip(
                            selected = st.burstCount == cnt,
                            onClick = { onSendCommand(cmd) },
                            label = { Text("${cnt}x") }
                        )
                    }
                }
            }
        }

        // 5. Temple Touch & Swipe Gestures
        item {
            SectionCard(title = "Touch & Swipe Gestures", icon = Icons.Default.TouchApp) {
                Text(
                    "Tap any action pill to cycle what that temple gesture triggers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NeoColors.TextMuted
                )
                listOf(
                    Triple("Slide Forward", "07", st.gestureFrontSlide),
                    Triple("Slide Backward", "08", st.gestureBackSlide),
                    Triple("Single Tap", "09", st.gestureSingleTap),
                    Triple("Double Tap", "10", st.gestureDoubleTap),
                    Triple("Triple Tap", "11", st.gestureTripleTap)
                ).forEach { (name, slot, currentAction) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(name, style = MaterialTheme.typography.bodyMedium)
                        FilledTonalButton(
                            onClick = {
                                val next = nextGestureAction(currentAction)
                                onSendCommand(S1BleProtocol.buildGestureCommand(slot, next))
                            }
                        ) {
                            Text(S1BleProtocol.gestureActionLabel(currentAction))
                        }
                    }
                }
                OutlinedButton(
                    onClick = { onSendCommand(S1BleProtocol.Commands.RESET_GESTURES) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reset Gestures to Factory Defaults")
                }
            }
        }

        // 6. Wi-Fi & Device Maintenance
        item {
            SectionCard(title = "Wi-Fi Direct & Maintenance") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = onSendCommand.let { send -> { send(S1BleProtocol.Commands.ENABLE_WIFI_MODE) } },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Enable Wi-Fi")
                    }
                    OutlinedButton(
                        onClick = onDisconnectWifi,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.WifiOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Disconnect Wi-Fi")
                    }
                }
                OutlinedButton(
                    onClick = { onSendCommand(S1BleProtocol.Commands.CLEAR_CACHE) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Clear Cache")
                }
                OutlinedButton(
                    onClick = { onSendCommand(S1BleProtocol.Commands.RESET_DEVICE) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NeoColors.StatusCoral),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Restart / Reset Glasses Config")
                }
            }
        }

        // 7. Complete Glasses Controls & Original Software Guide
        item {
            GlassesUsageGuideCard(initiallyExpanded = true)
        }
    }
}

@Composable
private fun GlassesUsageGuideCard(initiallyExpanded: Boolean = false) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    SectionCard(title = "Glasses Controls & Quick Guide", icon = Icons.Default.Info) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
        ) {
            Text(
                text = if (expanded) {
                    "Buttons, touchpad volume, video, notes & voice commands (tap to collapse)"
                } else {
                    "Tap to view button, video, volume & note-taking instructions"
                },
                style = MaterialTheme.typography.bodySmall,
                color = NeoColors.TextMuted,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = NeoColors.AccentCyan
            )
        }

        if (expanded) {
            GuideSectionBlock(
                heading = "Shooting Button (Physical Key)",
                lines = listOf(
                    "Single short press: Take a photo (or stop active video recording / answer or end call)",
                    "Press & hold 1–2s: Start video recording (white status light stays on; front privacy light flashes)",
                    "Double press: Interrupt AI voice response",
                    "Press & hold 8s: Reset Bluetooth / enter pairing mode (blue light flashes)"
                )
            )
            GuideSectionBlock(
                heading = "Temple Touchpad (Volume & Media)",
                lines = listOf(
                    "Swipe backward: Turn UP volume",
                    "Swipe forward: Turn DOWN volume",
                    "Single tap: Play / Pause music, Answer / End call",
                    "Double tap: Next track (customizable in Quick Gesture Slots above)",
                    "Triple tap: Previous track"
                )
            )
            GuideSectionBlock(
                heading = "Taking & Analyzing Notes, Photos & Videos",
                lines = listOf(
                    "WAV Voice Notes (Audio Files): Tap 'Memo' in the app (or say 'Hi Neo, Audio / Stop'). Open Media tab to download, play, transcribe verbatim, and summarize in your chosen language.",
                    "AI Live Continuous Notes: Enable 'Continuous Note Mode (AI)' in Setup -> tap 'Voice Talk' to dictate continuously while AI organizes clean bullet points.",
                    "Photos & Videos: Sync via Media tab, tap any photo or video -> 'Analyze' to inspect visuals (plus audio track for clips <= 50 MB on Gemini) in your selected feedback language."
                )
            )
            GuideSectionBlock(
                heading = "Voice Commands (\"Hey Neo\" / \"Hi Neo\")",
                lines = listOf(
                    "Photos: \"Hi Neo, Photo\" or \"Two / Three / Four / Five in a row\"",
                    "Video & Audio: \"Hi Neo, Video / Stop\" • \"Hi Neo, Audio / Stop\"",
                    "Playback & Volume: \"Hi Neo, Increase volume / Turn down volume / Play / Pause / Next track\"",
                    "Calls: \"Hi Neo, Answer call / Hang up\""
                )
            )
            GuideSectionBlock(
                heading = "Power, Sensors & Charging",
                lines = listOf(
                    "Open temple arms: Power ON (announces battery level when worn). Close arms: Power OFF (red LED flashes).",
                    "Wear Detection Sensor: When ON, taking off the glasses pauses physical buttons and audio. Turn it OFF above if you shoot while holding them in your hand.",
                    "Head Gestures (when enabled): Nod once to take photo / cancel recording / answer call; Shake head to toggle video / hang up.",
                    "Charging Case LEDs: Solid red light on glasses while charging (turns off when full). Case indicator breathes while charging and turns solid green when full."
                )
            )
        }
    }
}

@Composable
private fun GuideSectionBlock(heading: String, lines: List<String>) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, NeoColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = heading,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = NeoColors.AccentCyan
            )
            lines.forEach { line ->
                Text(
                    text = "• $line",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, NeoColors.BorderSubtle),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, tint = NeoColors.AccentCyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            content()
        }
    }
}

@Composable
private fun TelemetryBadge(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, NeoColors.BorderSubtle)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = NeoColors.AccentCyan, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(text, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun SensorSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = NeoColors.TextMuted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSetupScreen(
    uiState: MainUiState,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onApplyAndReconnect: (String, String) -> Unit,
    onRefreshAudioRoute: () -> Unit
) {
    val s = uiState.settings
    var showKeys by remember { mutableStateOf(false) }
    // Local draft state avoids cursor jumping or reverted edits while DataStore writes asynchronously
    var systemPromptDraft by remember { mutableStateOf(s.systemPrompt) }
    var customLanguageDraft by remember { mutableStateOf(s.responseLanguage) }
    var promptEdited by remember { mutableStateOf(false) }
    var langEdited by remember { mutableStateOf(false) }

    LaunchedEffect(s.systemPrompt) {
        if (!promptEdited) systemPromptDraft = s.systemPrompt
    }
    LaunchedEffect(s.responseLanguage) {
        if (!langEdited) customLanguageDraft = s.responseLanguage
    }

    val latestPromptDraft by rememberUpdatedState(systemPromptDraft)
    val latestLangDraft by rememberUpdatedState(customLanguageDraft)
    val latestPromptEdited by rememberUpdatedState(promptEdited)
    val latestLangEdited by rememberUpdatedState(langEdited)
    val latestSavedPrompt by rememberUpdatedState(s.systemPrompt)
    val latestSavedLang by rememberUpdatedState(s.responseLanguage)

    // Auto-persist edited prompt/language if the user leaves the Setup tab without pressing Save
    DisposableEffect(Unit) {
        onDispose {
            val nextPrompt = latestPromptDraft.trim()
            val nextLang = latestLangDraft.trim()
            val shouldSavePrompt = latestPromptEdited && nextPrompt.isNotEmpty() && nextPrompt != latestSavedPrompt
            val shouldSaveLang = latestLangEdited && nextLang.isNotEmpty() && nextLang != latestSavedLang
            if (shouldSavePrompt || shouldSaveLang) {
                onUpdateSettings { cur ->
                    cur.copy(
                        systemPrompt = if (shouldSavePrompt) nextPrompt else cur.systemPrompt,
                        responseLanguage = if (shouldSaveLang) nextLang else cur.responseLanguage
                    )
                }
            }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(14.dp)
    ) {
        SectionCard(title = "Audio-Friendly AI Provider") {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Show / hide API keys", style = MaterialTheme.typography.bodySmall, color = NeoColors.TextMuted)
                IconButton(onClick = { showKeys = !showKeys }) {
                    Icon(if (showKeys) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle API key visibility")
                }
            }

            AiProviderType.entries.forEach { provider ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onUpdateSettings { it.copy(aiProvider = provider) } }
                        .padding(vertical = 2.dp)
                ) {
                    RadioButton(
                        selected = s.aiProvider == provider,
                        onClick = { onUpdateSettings { it.copy(aiProvider = provider) } }
                    )
                    Text(provider.displayName)
                }
            }

            val visual = if (showKeys) VisualTransformation.None else PasswordVisualTransformation()

            when (s.aiProvider) {
                AiProviderType.GEMINI_LIVE -> {
                    OutlinedTextField(
                        value = s.geminiApiKey,
                        onValueChange = { v -> onUpdateSettings { it.copy(geminiApiKey = v) } },
                        label = { Text("Gemini API Key") },
                        visualTransformation = visual,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    AiModelDropdown(
                        label = "Live Voice Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.TEXT,
                        currentModel = s.geminiModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(geminiModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Chat / Text Model (REST)",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.IMAGE,
                        currentModel = s.geminiTextModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(geminiTextModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Vision / Photo Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.IMAGE,
                        currentModel = s.geminiVisionModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(geminiVisionModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Audio Memo Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.AUDIO,
                        currentModel = s.geminiAudioModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(geminiAudioModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Video Analysis Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.VIDEO,
                        currentModel = s.geminiVideoModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(geminiVideoModel = picked) } }
                    )
                }

                AiProviderType.OPENAI_REALTIME -> {
                    OutlinedTextField(
                        value = s.openAiApiKey,
                        onValueChange = { v -> onUpdateSettings { it.copy(openAiApiKey = v) } },
                        label = { Text("OpenAI API Key") },
                        visualTransformation = visual,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    AiModelDropdown(
                        label = "Realtime Chat Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.TEXT,
                        currentModel = s.openAiTextModel.ifBlank { s.openAiModel },
                        onModelSelected = { picked ->
                            onUpdateSettings { it.copy(openAiTextModel = picked, openAiModel = picked) }
                        }
                    )
                    AiModelDropdown(
                        label = "Vision / Photo Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.IMAGE,
                        currentModel = s.openAiVisionModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(openAiVisionModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Transcription / TTS Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.AUDIO,
                        currentModel = s.openAiAudioModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(openAiAudioModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Video Analysis Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.VIDEO,
                        currentModel = s.openAiVideoModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(openAiVideoModel = picked) } }
                    )
                }

                AiProviderType.CUSTOM_PIPELINE -> {
                    OutlinedTextField(
                        value = s.customBaseUrl,
                        onValueChange = { v -> onUpdateSettings { it.copy(customBaseUrl = v) } },
                        label = { Text("OpenAI-Compatible Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = s.customApiKey,
                        onValueChange = { v -> onUpdateSettings { it.copy(customApiKey = v) } },
                        label = { Text("API Key (optional for local servers)") },
                        visualTransformation = visual,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    AiModelDropdown(
                        label = "Chat Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.TEXT,
                        currentModel = s.customChatModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(customChatModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "Vision Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.IMAGE,
                        currentModel = s.customVisionModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(customVisionModel = picked) } }
                    )
                    AiModelDropdown(
                        label = "STT / TTS Model",
                        provider = s.aiProvider,
                        category = com.neomix.ai.glasses.ai.AiModelCategory.AUDIO,
                        currentModel = s.customSttModel,
                        onModelSelected = { picked -> onUpdateSettings { it.copy(customSttModel = picked) } }
                    )
                    OutlinedTextField(
                        value = s.customTtsModel,
                        onValueChange = { v -> onUpdateSettings { it.copy(customTtsModel = v) } },
                        label = { Text("TTS Model (leave blank for device TTS)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Text("AI Style & Personality Prompt", style = MaterialTheme.typography.labelLarge)
            val stylePresets = listOf(
                "Concise Helper" to "You are a concise, helpful smart-glasses assistant. Describe what the user sees clearly and follow spoken instructions directly.",
                "Detailed Narrator" to "You are an observant visual narrator. Describe scenes, text, labels, people, and surroundings in rich, clear detail.",
                "Note Taker" to "You are an organized executive note-taker. Extract key facts, numbers, and actionable bullet points cleanly.",
                "Language Tutor" to "You are a patient bilingual tutor. Explain signs, menus, and conversations naturally with helpful context."
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                stylePresets.forEach { (label, promptText) ->
                    val selected = systemPromptDraft.trim() == promptText
                    FilterChip(
                        selected = selected,
                        onClick = {
                            systemPromptDraft = promptText
                            promptEdited = false
                            onUpdateSettings { it.copy(systemPrompt = promptText) }
                        },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = NeoColors.AccentIndigo.copy(alpha = 0.22f),
                            selectedLabelColor = NeoColors.AccentIndigo
                        )
                    )
                }
            }
            OutlinedTextField(
                value = systemPromptDraft,
                onValueChange = {
                    systemPromptDraft = it
                    promptEdited = true
                },
                label = { Text("Assistant Style / System Description") },
                placeholder = { Text("Describe how the AI should speak, behave, and format answers...") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledTonalButton(
                    enabled = systemPromptDraft.isNotBlank() && (promptEdited || systemPromptDraft.trim() != s.systemPrompt),
                    onClick = {
                        promptEdited = false
                        onUpdateSettings { it.copy(systemPrompt = systemPromptDraft.trim()) }
                    }
                ) {
                    Text("Save AI Style")
                }
            }
        }

        SectionCard(title = "AI Capture Mode") {
            Text(
                "What new captures (Ask Vision, auto-analyzed photos, memos, videos) are used for.",
                style = MaterialTheme.typography.bodySmall,
                color = NeoColors.TextMuted
            )
            com.neomix.ai.glasses.data.AiCaptureMode.entries.forEach { mode ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onUpdateSettings { it.copy(aiCaptureMode = mode) } }
                        .padding(vertical = 2.dp)
                ) {
                    RadioButton(
                        selected = s.aiCaptureMode == mode,
                        onClick = { onUpdateSettings { it.copy(aiCaptureMode = mode) } }
                    )
                    Column {
                        Text(mode.displayName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            mode.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = NeoColors.TextMuted
                        )
                    }
                }
            }
        }

        SectionCard(title = "Photo & Audio Automation") {
            Text("Feedback Language (Photos, Videos & Voice Notes)", style = MaterialTheme.typography.labelLarge)
            Text(
                "Choose a preset or type any custom language freely below, then tap Save Language.",
                style = MaterialTheme.typography.bodySmall,
                color = NeoColors.TextMuted
            )
            val presetLanguages = listOf(
                "Auto",
                "English",
                "Hungarian",
                "Deutsch",
                "Español",
                "Français",
                "Italiano",
                "Português",
                "中文",
                "日本語"
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                presetLanguages.forEach { lang ->
                    val selected = s.responseLanguage.equals(lang, ignoreCase = true)
                    FilterChip(
                        selected = selected,
                        onClick = {
                            customLanguageDraft = lang
                            langEdited = false
                            onUpdateSettings { it.copy(responseLanguage = lang) }
                        },
                        label = { Text(lang) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = NeoColors.AccentCyan.copy(alpha = 0.22f),
                            selectedLabelColor = NeoColors.AccentCyan
                        )
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = customLanguageDraft,
                    onValueChange = {
                        customLanguageDraft = it
                        langEdited = true
                    },
                    label = { Text("Type Any Feedback Language") },
                    placeholder = { Text("e.g. Hungarian, Polski, Svenska, Turkish") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    enabled = customLanguageDraft.isNotBlank() && (langEdited || customLanguageDraft.trim() != s.responseLanguage),
                    onClick = {
                        val cleaned = customLanguageDraft.trim()
                        if (cleaned.isNotEmpty()) {
                            langEdited = false
                            onUpdateSettings { it.copy(responseLanguage = cleaned) }
                        }
                    }
                ) {
                    Text("Save")
                }
            }

            SensorSwitchRow(
                title = "Continuous Note Mode (AI)",
                subtitle = "Format spoken dictation into concise structured bulleted notes and stay ready for continuous input",
                checked = s.continuousVoiceSession,
                onCheckedChange = { c -> onUpdateSettings { it.copy(continuousVoiceSession = c) } }
            )
            SensorSwitchRow(
                title = "Auto-download & AI describe new photos",
                subtitle = "Downloads newly taken photos via Wi-Fi Direct and speaks what is on them",
                checked = s.autoSyncAndDescribeNewPhotos,
                onCheckedChange = { c -> onUpdateSettings { it.copy(autoSyncAndDescribeNewPhotos = c) } }
            )
            SensorSwitchRow(
                title = "Auto-analyze BLE AI Snap photos",
                subtitle = "Analyze quick JPEG frames sent directly over BLE",
                checked = s.autoAnalyzeBlePhotos,
                onCheckedChange = { c -> onUpdateSettings { it.copy(autoAnalyzeBlePhotos = c) } }
            )
            SensorSwitchRow(
                title = "Auto-analyze downloaded gallery photos",
                subtitle = "Send manually downloaded photos from Media tab straight to AI",
                checked = s.autoAnalyzeSyncedPhotos,
                onCheckedChange = { c -> onUpdateSettings { it.copy(autoAnalyzeSyncedPhotos = c) } }
            )
            SensorSwitchRow(
                title = "Auto-transcribe downloaded WAV notes",
                subtitle = "Automatically transcribe and summarize downloaded voice recordings",
                checked = s.autoTranscribeAudioNotes,
                onCheckedChange = { c -> onUpdateSettings { it.copy(autoTranscribeAudioNotes = c) } }
            )

            Text("Audio Playback Route", style = MaterialTheme.typography.labelLarge)
            AudioOutputPreference.entries.forEach { pref ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateSettings { it.copy(audioOutputPreference = pref) }
                            onRefreshAudioRoute()
                        }
                ) {
                    RadioButton(
                        selected = s.audioOutputPreference == pref,
                        onClick = {
                            onUpdateSettings { it.copy(audioOutputPreference = pref) }
                            onRefreshAudioRoute()
                        }
                    )
                    Text(pref.displayName, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        Button(
            onClick = {
                val promptToSave = systemPromptDraft.trim().ifEmpty { s.systemPrompt }
                val langToSave = customLanguageDraft.trim().ifEmpty { s.responseLanguage }
                promptEdited = false
                langEdited = false
                onApplyAndReconnect(promptToSave, langToSave)
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Apply & Connect AI Session", fontWeight = FontWeight.SemiBold)
        }

        GlassesUsageGuideCard(initiallyExpanded = false)
    }
}

/**
 * Per-category AI model picker backed by [com.neomix.ai.glasses.ai.AiModelCatalog].
 * Budget models are listed first; a "Custom…" entry reveals a free-text field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiModelDropdown(
    label: String,
    provider: AiProviderType,
    category: com.neomix.ai.glasses.ai.AiModelCategory,
    currentModel: String,
    onModelSelected: (String) -> Unit
) {
    val catalog = com.neomix.ai.glasses.ai.AiModelCatalog.modelsFor(provider, category)
    var expanded by remember { mutableStateOf(false) }
    var customMode by remember(currentModel) {
        mutableStateOf(
            currentModel.isNotBlank() && catalog.none { it.id == currentModel }
        )
    }
    var customText by remember(currentModel) { mutableStateOf(currentModel) }

    val selectedId = if (customMode) {
        com.neomix.ai.glasses.ai.AiModelCatalog.CUSTOM_PICK
    } else {
        com.neomix.ai.glasses.ai.AiModelCatalog.defaultIdFor(provider, category, currentModel)
    }
    val displayText = if (customMode) customText else selectedId

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = displayText,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            catalog.forEach { model ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                model.id,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (model.id == selectedId && !customMode) FontWeight.SemiBold else FontWeight.Normal
                            )
                            Text(
                                "${model.tier.label}" + if (model.note.isNotBlank()) " · ${model.note}" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeoColors.TextMuted
                            )
                        }
                    },
                    onClick = {
                        customMode = false
                        onModelSelected(model.id)
                        expanded = false
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("Custom…", fontWeight = FontWeight.SemiBold) },
                onClick = {
                    customMode = true
                    customText = ""
                    expanded = false
                }
            )
        }
    }

    if (customMode) {
        OutlinedTextField(
            value = customText,
            onValueChange = {
                customText = it
                onModelSelected(it.trim())
            },
            label = { Text("Custom $label model ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
