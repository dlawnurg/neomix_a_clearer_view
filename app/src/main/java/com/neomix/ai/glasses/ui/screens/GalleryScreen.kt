package com.neomix.ai.glasses.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.neomix.ai.glasses.MainUiState
import com.neomix.ai.glasses.hardware.GlassesMediaItem
import com.neomix.ai.glasses.hardware.WifiSyncState
import com.neomix.ai.glasses.ui.theme.NeoColors
import java.io.File

@Composable
fun GalleryScreen(
    uiState: MainUiState,
    onEnableWifiAndFetch: () -> Unit,
    onConnectWifiManual: (String, String) -> Unit,
    onFetchRemoteOnly: () -> Unit,
    onDisconnectWifi: () -> Unit,
    onDownloadItem: (GlassesMediaItem) -> Unit,
    onDeleteRemoteItem: (GlassesMediaItem) -> Unit,
    onSendLocalPhotoToAi: (File, String) -> Unit,
    onSendLocalAudioToAi: (File, String?) -> Unit = { _, _ -> },
    onSendLocalVideoToAi: (File, String?) -> Unit = { _, _ -> },
    onOpenLogs: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAdvancedWifi by remember { mutableStateOf(false) }
    var previewPhoto by remember { mutableStateOf<GlassesMediaItem?>(null) }
    var previewAudio by remember { mutableStateOf<GlassesMediaItem?>(null) }
    var previewVideo by remember { mutableStateOf<GlassesMediaItem?>(null) }
    var customSsid by remember(uiState.glassesStatus.wifiSsid) {
        mutableStateOf(uiState.glassesStatus.wifiSsid)
    }
    var customPass by remember(uiState.glassesStatus.wifiPassword) {
        mutableStateOf(uiState.glassesStatus.wifiPassword)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(14.dp)
    ) {
        // Segmented Pill Header
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, NeoColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(modifier = Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    "Phone (${uiState.localMedia.size})" to 0,
                    "Glasses (${uiState.remoteMedia.size})" to 1
                ).forEach { (label, idx) ->
                    val selected = selectedTab == idx
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) NeoColors.AccentCyan.copy(alpha = 0.2f) else Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { selectedTab = idx }
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) NeoColors.AccentCyan else NeoColors.TextMuted
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (selectedTab == 1) {
            Card(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, NeoColors.BorderSubtle),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = when (val s = uiState.wifiSyncState) {
                            is WifiSyncState.Idle -> "Wi-Fi Direct Idle (192.168.49.x)"
                            is WifiSyncState.Connecting -> "Pairing ${s.ssid}..."
                            is WifiSyncState.Connected -> "Connected to Glasses Wi-Fi Direct"
                            is WifiSyncState.Syncing -> s.message
                            is WifiSyncState.Error -> "Error: ${s.message}"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (uiState.wifiSyncState is WifiSyncState.Error) NeoColors.StatusCoral else MaterialTheme.colorScheme.onSurface
                    )

                    if (uiState.wifiSyncState is WifiSyncState.Error) {
                        TextButton(onClick = onOpenLogs) {
                            Text("View Full Error in Logs Tab")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = onEnableWifiAndFetch, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Sync Glasses")
                        }
                        FilledTonalButton(onClick = onFetchRemoteOnly) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Refresh")
                        }
                    }

                    if (uiState.wifiSyncState !is WifiSyncState.Idle || uiState.glassesStatus.wifiModeEnabled) {
                        OutlinedButton(onClick = onDisconnectWifi, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.WifiOff, contentDescription = null, modifier = Modifier.size(16.dp), tint = NeoColors.StatusAmber)
                            Spacer(Modifier.width(6.dp))
                            Text("Disconnect Wi-Fi (Enable Camera Shutter)")
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAdvancedWifi = !showAdvancedWifi }
                    ) {
                        Text(
                            "Manual SSID / Password",
                            style = MaterialTheme.typography.labelMedium,
                            color = NeoColors.TextMuted,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            if (showAdvancedWifi) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = NeoColors.TextMuted
                        )
                    }

                    if (showAdvancedWifi) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = customSsid,
                                onValueChange = { customSsid = it },
                                label = { Text("Glasses SSID") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = customPass,
                                onValueChange = { customPass = it },
                                label = { Text("Password") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (customSsid.isNotBlank()) {
                            FilledTonalButton(
                                onClick = { onConnectWifiManual(customSsid.trim(), customPass.trim()) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Connect & Fetch")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        val items = if (selectedTab == 0) uiState.localMedia else uiState.remoteMedia
        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (selectedTab == 0) "No photos, videos, or audio notes saved yet." else "Tap Sync Glasses to connect via Wi-Fi Direct and browse media.",
                    color = NeoColors.TextMuted
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(152.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(items, key = { it.remoteUrl }) { item ->
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, NeoColors.BorderSubtle),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                when {
                                    item.isVideo -> previewVideo = item
                                    item.isAudio -> previewAudio = item
                                    else -> previewPhoto = item
                                }
                            }
                    ) {
                        Column {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(126.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (item.isAudio) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(NeoColors.AccentIndigo.copy(alpha = 0.16f))
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(
                                                imageVector = Icons.Default.GraphicEq,
                                                contentDescription = "Audio note",
                                                modifier = Modifier.size(38.dp),
                                                tint = NeoColors.AccentCyan
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = item.name.substringAfterLast('.', "WAV").uppercase() + " NOTE",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = NeoColors.AccentCyan
                                            )
                                        }
                                    }
                                } else {
                                    AsyncImage(
                                        model = item.localFile ?: item.remoteUrl,
                                        contentDescription = item.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (item.isVideo) {
                                        Icon(
                                            imageVector = Icons.Default.PlayCircle,
                                            contentDescription = "Play video",
                                            modifier = Modifier.size(42.dp),
                                            tint = NeoColors.AccentCyan
                                        )
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selectedTab == 1) {
                                    IconButton(onClick = { onDownloadItem(item) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Download, contentDescription = "Download", modifier = Modifier.size(16.dp), tint = NeoColors.AccentCyan)
                                    }
                                    IconButton(onClick = { onDeleteRemoteItem(item) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(16.dp), tint = NeoColors.StatusCoral)
                                    }
                                } else if (!item.isVideo && !item.isAudio && item.localFile != null) {
                                    IconButton(
                                        onClick = {
                                            onSendLocalPhotoToAi(
                                                item.localFile,
                                                "Analyze this photo from my smart glasses and describe what you see."
                                            )
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = "Ask AI", modifier = Modifier.size(16.dp), tint = NeoColors.AccentCyan)
                                    }
                                } else if (item.isAudio && item.localFile != null) {
                                    IconButton(
                                        onClick = { onSendLocalAudioToAi(item.localFile, null) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = "Transcribe Audio Note", modifier = Modifier.size(16.dp), tint = NeoColors.StatusMint)
                                    }
                                } else if (item.isVideo && item.localFile != null) {
                                    IconButton(
                                        onClick = { onSendLocalVideoToAi(item.localFile, null) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = "Analyze Video", modifier = Modifier.size(16.dp), tint = NeoColors.AccentIndigo)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    previewPhoto?.let { item ->
        var prompt by remember { mutableStateOf("What is in this photo? Give helpful feedback.") }
        AlertDialog(
            onDismissRequest = { previewPhoto = null },
            title = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    AsyncImage(
                        model = item.localFile ?: item.remoteUrl,
                        contentDescription = item.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    if (item.localFile != null) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            label = { Text("Instruction for AI") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                if (item.localFile != null) {
                    Button(
                        onClick = {
                            onSendLocalPhotoToAi(item.localFile, prompt)
                            previewPhoto = null
                        }
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Send to AI")
                    }
                } else {
                    Button(
                        onClick = {
                            onDownloadItem(item)
                            previewPhoto = null
                        }
                    ) {
                        Text("Download to Phone")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { previewPhoto = null }) { Text("Close") }
            }
        )
    }

    previewVideo?.let { videoItem ->
        Media3VideoDialog(
            item = videoItem,
            onDownload = {
                onDownloadItem(videoItem)
                previewVideo = null
            },
            onAnalyze = { file, customPrompt ->
                onSendLocalVideoToAi(file, customPrompt.takeIf { it.isNotBlank() })
                previewVideo = null
            },
            onDismiss = { previewVideo = null }
        )
    }

    previewAudio?.let { audioItem ->
        AudioNotePreviewDialog(
            item = audioItem,
            onDownload = {
                onDownloadItem(audioItem)
                previewAudio = null
            },
            onTranscribe = { file, customPrompt ->
                onSendLocalAudioToAi(file, customPrompt.takeIf { it.isNotBlank() })
                previewAudio = null
            },
            onDismiss = { previewAudio = null }
        )
    }
}

@Composable
private fun AudioNotePreviewDialog(
    item: GlassesMediaItem,
    onDownload: () -> Unit,
    onTranscribe: (File, String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val mediaUrl = item.localFile?.toURI()?.toString() ?: item.remoteUrl
    var prompt by remember { mutableStateOf("Transcribe this voice note accurately and summarize the key points.") }
    val player = remember(mediaUrl) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(mediaUrl))
            prepare()
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            controllerShowTimeoutMs = 0
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                )
                if (item.localFile != null) {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text("Transcription / AI instruction") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(
                        "Download this audio note to your phone first to transcribe and analyze it offline/online.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NeoColors.TextMuted
                    )
                }
            }
        },
        confirmButton = {
            if (item.localFile != null) {
                Button(onClick = { onTranscribe(item.localFile, prompt) }) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Transcribe & Ask AI")
                }
            } else {
                Button(onClick = onDownload) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Download WAV")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun Media3VideoDialog(
    item: GlassesMediaItem,
    onDownload: () -> Unit,
    onAnalyze: (File, String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val mediaUrl = item.localFile?.toURI()?.toString() ?: item.remoteUrl
    var prompt by remember { mutableStateOf("Describe what happens in this video, any visible text or objects, and audio context.") }
    val player = remember(mediaUrl) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(mediaUrl))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                )
                if (item.localFile != null) {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text("Video instruction for AI") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(
                        "Download this video to your phone to analyze it with AI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = NeoColors.TextMuted
                    )
                }
            }
        },
        confirmButton = {
            if (item.localFile != null) {
                Button(onClick = { onAnalyze(item.localFile, prompt) }) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Analyze Video")
                }
            } else {
                Button(onClick = onDownload) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Download Video")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
