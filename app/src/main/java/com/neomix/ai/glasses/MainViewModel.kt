package com.neomix.ai.glasses

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.neomix.ai.glasses.ai.AiChatMessage
import com.neomix.ai.glasses.ai.AiConnectionState
import com.neomix.ai.glasses.audio.AudioRouteState
import com.neomix.ai.glasses.data.AppSettings
import com.neomix.ai.glasses.hardware.BleConnectionState
import com.neomix.ai.glasses.hardware.GlassesMediaItem
import com.neomix.ai.glasses.hardware.GlassesStatus
import com.neomix.ai.glasses.hardware.S1BleEvent
import com.neomix.ai.glasses.hardware.S1BleProtocol
import com.neomix.ai.glasses.hardware.S1ForegroundService
import com.neomix.ai.glasses.hardware.ScannedBleDevice
import com.neomix.ai.glasses.hardware.WifiSyncState
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class MainUiState(
    val settings: AppSettings = AppSettings(),
    val glassesStatus: GlassesStatus = GlassesStatus(),
    val scannedDevices: List<ScannedBleDevice> = emptyList(),
    val audioRoute: AudioRouteState = AudioRouteState(),
    val aiState: AiConnectionState = AiConnectionState.IDLE,
    val aiDetail: String? = null,
    val messages: List<AiChatMessage> = emptyList(),
    val isPhoneMicListening: Boolean = false,
    val wifiSyncState: WifiSyncState = WifiSyncState.Idle,
    val remoteMedia: List<GlassesMediaItem> = emptyList(),
    val localMedia: List<GlassesMediaItem> = emptyList(),
    val isVideoRecording: Boolean = false,
    val isAudioRecording: Boolean = false
)

/**
 * Coordinates hardware BLE/Wi-Fi state, Bluetooth audio status, and AI orchestrator streams
 * into a single immutable [MainUiState] consumed by the Jetpack Compose UI.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NeoMixApp
    private val isRecordingFlow = kotlinx.coroutines.flow.MutableStateFlow(false)

    init {
        viewModelScope.launch {
            app.bleManager.events.collect { ev ->
                if (ev is S1BleEvent.RecordingStopped) {
                    isRecordingFlow.value = false
                }
            }
        }
    }

    val uiState: StateFlow<MainUiState> = combine(
        app.settingsRepository.settingsFlow,
        app.bleManager.status,
        app.bleManager.scannedDevices,
        app.audioRouter.routeState,
        app.orchestrator.aiState,
        app.orchestrator.statusDetail,
        app.orchestrator.messages,
        app.orchestrator.isPhoneMicListening,
        app.wifiClient.syncState,
        app.wifiClient.remoteMedia,
        app.wifiClient.localMedia,
        isRecordingFlow,
        app.bleManager.isAudioRecording
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        MainUiState(
            settings = values[0] as AppSettings,
            glassesStatus = values[1] as GlassesStatus,
            scannedDevices = values[2] as List<ScannedBleDevice>,
            audioRoute = values[3] as AudioRouteState,
            aiState = values[4] as AiConnectionState,
            aiDetail = values[5] as String?,
            messages = values[6] as List<AiChatMessage>,
            isPhoneMicListening = values[7] as Boolean,
            wifiSyncState = values[8] as WifiSyncState,
            remoteMedia = values[9] as List<GlassesMediaItem>,
            localMedia = values[10] as List<GlassesMediaItem>,
            isVideoRecording = values[11] as Boolean,
            isAudioRecording = values[12] as Boolean
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState()
    )

    fun tryAutoReconnectIfConfigured() {
        viewModelScope.launch {
            val s = app.settingsRepository.settingsFlow.first()
            if (s.autoReconnect &&
                s.pairedDeviceAddress.isNotBlank() &&
                app.bleManager.status.value.connectionState == BleConnectionState.DISCONNECTED
            ) {
                connectDevice(s.pairedDeviceAddress, s.pairedDeviceName)
            }
        }
    }

    fun startScan() = app.bleManager.startScan()
    fun stopScan() = app.bleManager.stopScan()

    fun connectDevice(address: String, name: String) {
        viewModelScope.launch {
            app.settingsRepository.savePairedDevice(address, name)
            app.bleManager.connect(address, name)
            S1ForegroundService.start(app)
        }
    }

    fun disconnectDevice() {
        app.bleManager.disconnect()
        S1ForegroundService.stop(app)
    }

    fun forgetPairedDevice() {
        disconnectDevice()
        viewModelScope.launch { app.settingsRepository.clearPairedDevice() }
    }

    fun sendBleCommand(hex: String) = app.bleManager.sendHexCommand(hex)
    fun takePhoto() {
        app.bleManager.triggerTakePhoto()
        viewModelScope.launch {
            delay(1_800)
            app.bleManager.sendHexCommand(S1BleProtocol.Commands.QUERY_THUMBNAIL_COUNT)
        }
    }

    fun toggleVideoRecording() {
        val next = !isRecordingFlow.value
        isRecordingFlow.value = next
        if (next) {
            if (app.bleManager.isAudioRecording.value) app.bleManager.triggerStopAudioRecord()
            app.bleManager.triggerStartVideo()
        } else {
            app.bleManager.triggerStopVideo()
        }
    }

    fun toggleAudioRecording() {
        if (!app.bleManager.isAudioRecording.value) {
            isRecordingFlow.value = false
        }
        app.bleManager.toggleAudioRecord()
    }

    fun syncClockToGlasses() = app.bleManager.syncClockToGlasses()

    fun captureAndAskAi() = app.orchestrator.capturePhotoAndAskAi()
    fun toggleMicTalk() = app.orchestrator.togglePhoneMicSession()
    fun sendTextToAi(text: String) = app.orchestrator.sendTextToAi(text)
    fun sendPhotoToAi(jpegBytes: ByteArray, prompt: String) = app.orchestrator.sendPhotoToAi(jpegBytes, prompt)
    fun sendLocalFileToAi(file: File, prompt: String) {
        viewModelScope.launch {
            if (file.exists()) {
                app.orchestrator.sendPhotoToAi(file.readBytes(), prompt)
            }
        }
    }

    fun sendLocalAudioToAi(file: File, customPrompt: String? = null) {
        if (file.exists()) {
            app.orchestrator.sendAudioFileToAi(file, customPrompt)
        }
    }

    fun sendLocalVideoToAi(file: File, customPrompt: String? = null) {
        if (file.exists()) {
            app.orchestrator.sendVideoFileToAi(file, customPrompt)
        }
    }

    fun reconnectAi() {
        viewModelScope.launch { app.orchestrator.reconnectAi() }
    }

    fun applyAiSetupAndReconnect(systemPrompt: String, responseLanguage: String) {
        viewModelScope.launch {
            app.settingsRepository.updateSettings { cur ->
                cur.copy(
                    systemPrompt = systemPrompt.ifBlank { cur.systemPrompt },
                    responseLanguage = responseLanguage.ifBlank { cur.responseLanguage }
                )
            }
            val latest = app.settingsRepository.settingsFlow.first()
            app.orchestrator.applySettingsAndReconnect(latest)
        }
    }

    fun ensureAiReady() = app.orchestrator.ensureAiReadyIfConfigured()

    fun stopAiAudio() = app.orchestrator.stopAiAudio()
    fun clearChat() = app.orchestrator.clearConversation()
    fun refreshAudioRoute() = app.audioRouter.refreshRoute()

    fun enableWifiAndFetchMedia() {
        if (app.wifiClient.sessionMutex.isLocked) {
            DebugLogger.i(LogCategory.WIFI, "Wi-Fi sync already in progress; ignoring duplicate tap")
            return
        }
        viewModelScope.launch {
            app.wifiClient.sessionMutex.withLock {
                var st = app.bleManager.status.value
                if (st.connectionState != BleConnectionState.CONNECTED) {
                    val saved = app.settingsRepository.settingsFlow.first()
                    if (saved.pairedDeviceAddress.isNotBlank() && app.bleManager.isBluetoothEnabled()) {
                        app.wifiClient.setSyncStatus("Reconnecting BLE to glasses before Wi-Fi sync...")
                        app.bleManager.connect(saved.pairedDeviceAddress, saved.pairedDeviceName)
                        val deadline = System.currentTimeMillis() + 5_000L
                        while (System.currentTimeMillis() < deadline &&
                            app.bleManager.status.value.connectionState != BleConnectionState.CONNECTED
                        ) {
                            delay(150)
                        }
                        st = app.bleManager.status.value
                    }
                }
                if (st.connectionState != BleConnectionState.CONNECTED) {
                    app.wifiClient.setSyncError("Glasses BLE is not connected. Connect on Glasses tab or enter SSID manually below.")
                    return@withLock
                }

                if (!st.wifiModeEnabled || st.wifiSsid.isBlank()) {
                    app.wifiClient.setSyncStatus("Enabling glasses Wi-Fi Direct via BLE...")
                    val enabled = app.bleManager.ensureWifiModeEnabled()
                    st = app.bleManager.status.value
                    if (!enabled || !st.wifiModeEnabled) {
                        app.wifiClient.setSyncError("Glasses did not enter Wi-Fi Direct mode cleanly. Please tap Sync again.")
                        return@withLock
                    }
                    delay(500)
                }

                val targetName = st.wifiSsid.ifBlank { "Neomix" }
                DebugLogger.i(LogCategory.WIFI, "Connecting Wi-Fi Direct peer='$targetName' (wifiMode=${st.wifiModeEnabled})")
                val connected = app.wifiClient.connectViaWifiP2p(targetName)
                if (connected) {
                    delay(400)
                    val firstFetch = app.wifiClient.fetchRemoteMediaList()
                    if (firstFetch.isFailure) {
                        DebugLogger.w(LogCategory.WIFI, "Initial HTTP fetch failed; refreshing Wi-Fi Direct and retrying...")
                        app.bleManager.ensureWifiModeEnabled()
                        delay(500)
                        if (app.wifiClient.connectViaWifiP2p(targetName, forceFresh = true)) {
                            delay(400)
                            app.wifiClient.fetchRemoteMediaList()
                        }
                    }
                }
            }
        }
    }

    fun connectWifiWithCredentials(ssid: String, password: String) {
        viewModelScope.launch {
            app.wifiClient.sessionMutex.withLock {
                val useP2p = password.isBlank() ||
                    password == "12345678" ||
                    ssid.contains("-wI-", ignoreCase = true)
                val ok = if (useP2p) {
                    if (app.bleManager.status.value.connectionState == BleConnectionState.CONNECTED) {
                        app.bleManager.ensureWifiModeEnabled()
                        delay(500)
                    }
                    app.wifiClient.connectViaWifiP2p(ssid.ifBlank { "Neomix" }, forceFresh = true)
                } else {
                    app.wifiClient.connectToGlassesWifi(ssid, password)
                }
                if (ok) {
                    delay(400)
                    app.wifiClient.fetchRemoteMediaList()
                }
            }
        }
    }

    fun fetchRemoteMediaOnly() {
        viewModelScope.launch {
            app.wifiClient.sessionMutex.withLock {
                app.wifiClient.fetchRemoteMediaList()
            }
        }
    }

    fun disconnectGlassesWifi() {
        viewModelScope.launch {
            app.wifiClient.sessionMutex.withLock {
                val hadWifi = app.bleManager.status.value.wifiModeEnabled ||
                    app.wifiClient.syncState.value !is WifiSyncState.Idle ||
                    app.wifiClient.isP2pConnected()
                app.wifiClient.disconnectWifiAndWait()
                app.bleManager.ensureWifiModeDisabled(skipHttpWait = app.wifiClient.lastHttpCloseUnsupported)
                if (hadWifi) {
                    app.bleManager.refreshGattSessionIfConnected()
                }
            }
        }
    }

    fun downloadMediaItem(item: GlassesMediaItem) {
        viewModelScope.launch {
            app.wifiClient.sessionMutex.withLock {
                val existingLocal = app.wifiClient.localMedia.value
                    .firstOrNull { it.name == item.name }
                    ?.localFile
                    ?.takeIf { it.exists() }
                if (existingLocal != null) {
                    DebugLogger.i(LogCategory.WIFI, "${item.name} already cached locally")
                    handleDownloadedMediaAi(item, existingLocal)
                    return@withLock
                }

                val wasAlreadyP2pConnected = app.wifiClient.isP2pConnected()
                var openedTempWifi = false
                try {
                    if (!wasAlreadyP2pConnected) {
                        val st = app.bleManager.status.value
                        if (st.connectionState != BleConnectionState.CONNECTED) {
                            app.wifiClient.setSyncError("Glasses BLE is not connected; connect first to download ${item.name}.")
                            return@withLock
                        }
                        openedTempWifi = true
                        app.wifiClient.setSyncStatus("Connecting Wi-Fi Direct to download ${item.name}...")
                        val wifiReady = app.bleManager.ensureWifiModeEnabled()
                        if (!wifiReady) {
                            app.wifiClient.setSyncError("Glasses did not enter Wi-Fi Direct mode. Please retry in a moment.")
                            return@withLock
                        }
                        delay(500)
                        val peer = app.bleManager.status.value.wifiSsid.ifBlank { "Neomix" }
                        if (!app.wifiClient.connectViaWifiP2p(peer, forceFresh = false)) {
                            return@withLock
                        }
                        delay(400)
                    }

                    var res = app.wifiClient.downloadItem(item)
                    if (res.isFailure && app.wifiClient.isP2pConnected()) {
                        DebugLogger.w(LogCategory.WIFI, "Retrying HTTP download (${item.name}) on active P2P link...")
                        delay(500)
                        res = app.wifiClient.downloadItem(item)
                    }
                    if (res.isFailure) {
                        val st = app.bleManager.status.value
                        if (st.connectionState == BleConnectionState.CONNECTED) {
                            DebugLogger.w(
                                LogCategory.WIFI,
                                "Download failed (${item.name}); tearing down P2P and retrying the whole enable->connect->download sequence..."
                            )
                            openedTempWifi = true
                            // Full retry: tear the local P2P group + pooled HTTP connections down so the
                            // next attempt starts from a clean link (fixes stuck post-capture downloads).
                            runCatching { app.wifiClient.disconnectWifiAndWait() }
                            if (app.bleManager.ensureWifiModeEnabled()) {
                                delay(500)
                                val peer = app.bleManager.status.value.wifiSsid.ifBlank { "Neomix" }
                                if (app.wifiClient.connectViaWifiP2p(peer, forceFresh = true)) {
                                    delay(400)
                                    res = app.wifiClient.downloadItem(item)
                                }
                            }
                        }
                    }

                    res.onSuccess { file ->
                        handleDownloadedMediaAi(item, file)
                    }
                } finally {
                    // If this download had to open Wi-Fi temporarily from an idle state, tear it
                    // down and refresh GATT right away so the physical shutter stays armed.
                    if (openedTempWifi) {
                        delay(250)
                        app.wifiClient.disconnectWifiAndWait()
                        app.bleManager.ensureWifiModeDisabled(skipHttpWait = app.wifiClient.lastHttpCloseUnsupported)
                        app.bleManager.refreshGattSessionIfConnected()
                    }
                }
            }
        }
    }

    private fun handleDownloadedMediaAi(item: GlassesMediaItem, file: File) {
        val settings = uiState.value.settings
        DebugLogger.i(
            LogCategory.WIFI,
            "Download complete ${item.name}; autoPhoto=${settings.autoAnalyzeSyncedPhotos} autoAudio=${settings.autoTranscribeAudioNotes}"
        )
        if (!item.isVideo && !item.isAudio && settings.autoAnalyzeSyncedPhotos) {
            app.orchestrator.sendPhotoToAi(
                file.readBytes(),
                "Analyze this newly synced photo from my smart glasses."
            )
        } else if (item.isVideo && settings.autoSyncAndDescribeNewPhotos) {
            app.orchestrator.sendVideoFileToAi(file)
        } else if (item.isAudio && settings.autoTranscribeAudioNotes) {
            app.orchestrator.sendAudioFileToAi(file)
        }
    }

    fun deleteRemoteMedia(item: GlassesMediaItem) {
        viewModelScope.launch { app.wifiClient.deleteRemoteFile(item) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            app.settingsRepository.updateSettings(transform)
        }
    }
}
