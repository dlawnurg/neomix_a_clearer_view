package com.neomix.ai.glasses

import android.app.Application
import com.neomix.ai.glasses.ai.GlassesAiOrchestrator
import com.neomix.ai.glasses.audio.BluetoothAudioRouter
import com.neomix.ai.glasses.data.SettingsRepository
import com.neomix.ai.glasses.hardware.S1BleManager
import com.neomix.ai.glasses.hardware.S1WifiMediaClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class NeoMixApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var bleManager: S1BleManager
        private set
    lateinit var wifiClient: S1WifiMediaClient
        private set
    lateinit var audioRouter: BluetoothAudioRouter
        private set
    lateinit var orchestrator: GlassesAiOrchestrator
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        bleManager = S1BleManager(this)
        wifiClient = S1WifiMediaClient(this)
        audioRouter = BluetoothAudioRouter(this)
        orchestrator = GlassesAiOrchestrator(bleManager, wifiClient, audioRouter)

        appScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                bleManager.configureAutoReconnect(
                    enabled = settings.autoReconnect,
                    address = settings.pairedDeviceAddress,
                    name = settings.pairedDeviceName
                )
                orchestrator.updateSettings(settings)
            }
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        audioRouter.release()
        bleManager.disconnect()
        wifiClient.disconnectWifi()
    }
}
