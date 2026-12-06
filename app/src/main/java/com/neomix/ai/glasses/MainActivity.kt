package com.neomix.ai.glasses

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neomix.ai.glasses.ui.screens.AiSetupScreen
import com.neomix.ai.glasses.ui.screens.GalleryScreen
import com.neomix.ai.glasses.ui.screens.GlassesControlScreen
import com.neomix.ai.glasses.ui.screens.HomeAiScreen
import com.neomix.ai.glasses.ui.screens.LogsScreen
import com.neomix.ai.glasses.ui.theme.NeoMixTheme

/**
 * Single-activity Compose entry point hosting the five navigation destinations
 * (Assistant, Media, Glasses, Setup, and Logs) and requesting runtime BLE/Wi-Fi/Audio permissions.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            NeoMixTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                var currentTab by rememberSaveable { mutableIntStateOf(0) }
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.ensureAiReady()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    viewModel.tryAutoReconnectIfConfigured()
                }

                LaunchedEffect(Unit) {
                    val perms = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            add(Manifest.permission.BLUETOOTH_SCAN)
                            add(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.NEARBY_WIFI_DEVICES)
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }.toTypedArray()
                    permissionLauncher.launch(perms)
                }

                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = currentTab == 0,
                                onClick = { currentTab = 0 },
                                icon = { Icon(Icons.Default.AutoAwesome, contentDescription = null) },
                                label = { Text("Assistant") }
                            )
                            NavigationBarItem(
                                selected = currentTab == 1,
                                onClick = { currentTab = 1 },
                                icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                                label = { Text("Media") }
                            )
                            NavigationBarItem(
                                selected = currentTab == 2,
                                onClick = { currentTab = 2 },
                                icon = { Icon(Icons.Default.Bluetooth, contentDescription = null) },
                                label = { Text("Glasses") }
                            )
                            NavigationBarItem(
                                selected = currentTab == 3,
                                onClick = { currentTab = 3 },
                                icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                                label = { Text("Setup") }
                            )
                            NavigationBarItem(
                                selected = currentTab == 4,
                                onClick = { currentTab = 4 },
                                icon = { Icon(Icons.Default.BugReport, contentDescription = null) },
                                label = { Text("Logs") }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        when (currentTab) {
                            0 -> HomeAiScreen(
                                uiState = uiState,
                                onCaptureAndAskAi = viewModel::captureAndAskAi,
                                onToggleMic = viewModel::toggleMicTalk,
                                onTakePhoto = viewModel::takePhoto,
                                onToggleVideo = viewModel::toggleVideoRecording,
                                onToggleAudioRecord = viewModel::toggleAudioRecording,
                                onWifiSync = {
                                    viewModel.enableWifiAndFetchMedia()
                                    currentTab = 1
                                },
                                onSendText = viewModel::sendTextToAi,
                                onAnalyzePhoto = viewModel::sendPhotoToAi,
                                onReconnectAi = viewModel::reconnectAi,
                                onStopAudio = viewModel::stopAiAudio,
                                onClearChat = viewModel::clearChat,
                                onOpenDevicesTab = { currentTab = 2 },
                                onOpenAiSetupTab = { currentTab = 3 }
                            )

                            1 -> GalleryScreen(
                                uiState = uiState,
                                onEnableWifiAndFetch = viewModel::enableWifiAndFetchMedia,
                                onConnectWifiManual = viewModel::connectWifiWithCredentials,
                                onFetchRemoteOnly = viewModel::fetchRemoteMediaOnly,
                                onDisconnectWifi = viewModel::disconnectGlassesWifi,
                                onDownloadItem = viewModel::downloadMediaItem,
                                onDeleteRemoteItem = viewModel::deleteRemoteMedia,
                                onSendLocalPhotoToAi = { file, prompt ->
                                    viewModel.sendLocalFileToAi(file, prompt)
                                    currentTab = 0
                                },
                                onSendLocalAudioToAi = { file, prompt ->
                                    viewModel.sendLocalAudioToAi(file, prompt)
                                    currentTab = 0
                                },
                                onSendLocalVideoToAi = { file, prompt ->
                                    viewModel.sendLocalVideoToAi(file, prompt)
                                    currentTab = 0
                                },
                                onOpenLogs = { currentTab = 4 }
                            )

                            2 -> GlassesControlScreen(
                                uiState = uiState,
                                onStartScan = viewModel::startScan,
                                onStopScan = viewModel::stopScan,
                                onConnect = viewModel::connectDevice,
                                onDisconnect = viewModel::disconnectDevice,
                                onForget = viewModel::forgetPairedDevice,
                                onSendCommand = viewModel::sendBleCommand,
                                onTakePhoto = viewModel::takePhoto,
                                onCaptureAiPhoto = viewModel::captureAndAskAi,
                                onToggleVideo = viewModel::toggleVideoRecording,
                                onToggleAudioRecord = viewModel::toggleAudioRecording,
                                onSyncClock = viewModel::syncClockToGlasses,
                                onDisconnectWifi = viewModel::disconnectGlassesWifi,
                                onUpdateSettings = viewModel::updateSettings
                            )

                            3 -> AiSetupScreen(
                                uiState = uiState,
                                onUpdateSettings = viewModel::updateSettings,
                                onApplyAndReconnect = { prompt, lang ->
                                    viewModel.applyAiSetupAndReconnect(prompt, lang)
                                    currentTab = 0
                                },
                                onRefreshAudioRoute = viewModel::refreshAudioRoute
                            )

                            4 -> LogsScreen(uiState = uiState)
                        }
                    }
                }
            }
        }
    }
}
