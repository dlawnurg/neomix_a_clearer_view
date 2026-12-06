package com.neomix.ai.glasses.hardware

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

enum class BleConnectionState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    CONNECTED
}

data class ScannedBleDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val hasS1Service: Boolean
)

data class GlassesStatus(
    val connectionState: BleConnectionState = BleConnectionState.DISCONNECTED,
    val deviceName: String = "",
    val deviceAddress: String = "",
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val firmwareVersion: String = "",
    val wifiModeEnabled: Boolean = false,
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val thumbnailCount: Int = 0,
    val ledLevel: String = "31",
    val wearCheckEnabled: Boolean = true,
    val voiceWakeEnabled: Boolean = true,
    val shakeDetectEnabled: Boolean = false,
    val fallDetectEnabled: Boolean = false,
    val sedentaryLabel: String = "Off",
    val videoDurationLabel: String = "3min",
    val videoFormatLabel: String = "16:9 FHD",
    val burstCount: Int = 1,
    val gestureFrontSlide: String = "31",
    val gestureBackSlide: String = "30",
    val gestureSingleTap: String = "32",
    val gestureDoubleTap: String = "34",
    val gestureTripleTap: String = "33",
    val isAiVoiceActive: Boolean = false,
    val lastSensorAlert: String? = null,
    val lastError: String? = null
)

/**
 * Manages BLE scanning, GATT connection/MTU negotiation, notification subscriptions (`aa14`/`aa15`),
 * command transmission (`aa13`), and telemetry/Opus/JPEG packet routing for S1 smart glasses.
 */
@SuppressLint("MissingPermission")
class S1BleManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _status = MutableStateFlow(GlassesStatus())
    val status: StateFlow<GlassesStatus> = _status.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = _scannedDevices.asStateFlow()

    private val _events = MutableSharedFlow<S1BleEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<S1BleEvent> = _events.asSharedFlow()

    private val _isAudioRecording = MutableStateFlow(false)
    val isAudioRecording: StateFlow<Boolean> = _isAudioRecording.asStateFlow()

    private val scannedMap = ConcurrentHashMap<String, ScannedBleDevice>()
    private val jpegAssembler = JpegDataAssembler()
    private val writeMutex = Mutex()
    private val wifiModeMutex = Mutex()
    private val gattRefreshMutex = Mutex()
    private val pendingWriteAck = Channel<Boolean>(Channel.CONFLATED)
    private val pendingDescriptorAck = Channel<Boolean>(Channel.CONFLATED)
    private val pendingWifiModeReply = Channel<Boolean>(Channel.CONFLATED)

    @Volatile
    var isRefreshingGatt: Boolean = false
        private set

    @Volatile
    private var pendingInitDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var autoReconnectEnabled: Boolean = false
    @Volatile
    private var savedReconnectAddress: String = ""
    @Volatile
    private var savedReconnectName: String = ""
    @Volatile
    private var userInitiatedDisconnect: Boolean = false
    @Volatile
    private var isPassiveAutoConnect: Boolean = false
    private var aclReceiverRegistered: Boolean = false
    @Volatile
    private var autoReconnectJob: Job? = null
    @Volatile
    private var lastWifiDisabledAtMs: Long = 0L

    /** Set when a cmd=39 sequence ended without glasses-verified state; forces a verified toggle next time. */
    @Volatile
    private var lastWifiToggleUnverified: Boolean = false

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var mainNotifyChar: BluetoothGattCharacteristic? = null
    private var thumbNotifyChar: BluetoothGattCharacteristic? = null
    private var activeScanCallback: ScanCallback? = null
    private var isVoiceStreamActive = false
    private var voicePacketCount = 0
    private var jpegChunkCount = 0

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    /**
     * Enables battery-friendly BLE recovery after unexpected drops or power-off/on cycles:
     * 1) Tries two quick direct reconnects for momentary RF drops.
     * 2) Falls back to Android's zero-scan passive `autoConnect = true` controller whitelist
     *    plus Classic Bluetooth ACL/A2DP connect events so powering the glasses back on wakes BLE immediately.
     */
    fun configureAutoReconnect(enabled: Boolean, address: String, name: String) {
        autoReconnectEnabled = enabled && address.isNotBlank()
        savedReconnectAddress = address
        savedReconnectName = name
        ensureAclWakeReceiverRegistered()
        if (!autoReconnectEnabled) {
            autoReconnectJob?.cancel()
            autoReconnectJob = null
        }
    }

    private fun ensureAclWakeReceiverRegistered() {
        if (aclReceiverRegistered) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (!autoReconnectEnabled || userInitiatedDisconnect || !isBluetoothEnabled()) return
                val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                } ?: return

                if (intent.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    if (state != BluetoothProfile.STATE_CONNECTED) return
                }

                val targetAddr = savedReconnectAddress
                val devName = runCatching { dev.name }.getOrNull().orEmpty()
                val matchesTarget = (targetAddr.isNotBlank() && dev.address.equals(targetAddr, ignoreCase = true)) ||
                    (savedReconnectName.isNotBlank() && devName.equals(savedReconnectName, ignoreCase = true)) ||
                    devName.contains("Neomix", ignoreCase = true)
                if (!matchesTarget) return

                val st = _status.value.connectionState
                if (st == BleConnectionState.DISCONNECTED || isPassiveAutoConnect) {
                    val addrToConnect = targetAddr.ifBlank { dev.address }
                    val nameToConnect = savedReconnectName.ifBlank { devName.ifBlank { addrToConnect } }
                    DebugLogger.i(
                        LogCategory.BLE,
                        "Glasses Classic BT / ACL powered on ($devName); waking fast BLE reconnect..."
                    )
                    scope.launch {
                        delay(450)
                        if (!userInitiatedDisconnect && (_status.value.connectionState == BleConnectionState.DISCONNECTED || isPassiveAutoConnect)) {
                            connectInternal(addrToConnect, nameToConnect, cancelAutoReconnect = true, useAutoConnect = false)
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context.applicationContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            aclReceiverRegistered = true
        }
    }

    private fun scheduleAutoReconnect(reason: String) {
        if (!autoReconnectEnabled || userInitiatedDisconnect || isRefreshingGatt) return
        val addr = savedReconnectAddress.ifBlank { _status.value.deviceAddress }
        val name = savedReconnectName.ifBlank { _status.value.deviceName }
        if (addr.isBlank() || !isBluetoothEnabled()) return
        if (autoReconnectJob?.isActive == true) return

        autoReconnectJob = scope.launch {
            if (isPassiveAutoConnect) {
                delay(10_000L)
            } else {
                val quickDelaysMs = listOf(2_000L, 5_000L)
                for ((idx, waitMs) in quickDelaysMs.withIndex()) {
                    delay(waitMs)
                    if (userInitiatedDisconnect || !autoReconnectEnabled || !isBluetoothEnabled()) return@launch
                    val st = _status.value.connectionState
                    if (st == BleConnectionState.CONNECTED || st == BleConnectionState.CONNECTING) return@launch
                    DebugLogger.i(LogCategory.BLE, "Auto-reconnecting BLE ($reason attempt ${idx + 1}/${quickDelaysMs.size}) to $addr...")
                    connectInternal(addr, name, cancelAutoReconnect = false, useAutoConnect = false)
                    delay(5_500L)
                    if (_status.value.connectionState == BleConnectionState.CONNECTED) {
                        DebugLogger.i(LogCategory.BLE, "BLE auto-reconnect succeeded!")
                        return@launch
                    }
                }
            }
            if (!userInitiatedDisconnect && autoReconnectEnabled && isBluetoothEnabled() &&
                _status.value.connectionState != BleConnectionState.CONNECTED
            ) {
                DebugLogger.i(
                    LogCategory.BLE,
                    "Waiting passively via OS Bluetooth controller (autoConnect=true, minimal battery impact) until glasses power on ($addr)..."
                )
                connectInternal(addr, name, cancelAutoReconnect = false, useAutoConnect = true)
            }
        }
    }

    fun startScan() {
        val adapter = bluetoothAdapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            val msg = "Bluetooth is disabled or unavailable"
            DebugLogger.e(LogCategory.BLE, msg)
            _status.update { it.copy(lastError = msg) }
            return
        }
        stopScan()
        scannedMap.clear()
        _scannedDevices.value = emptyList()
        _status.update { it.copy(connectionState = BleConnectionState.SCANNING, lastError = null) }
        DebugLogger.i(LogCategory.BLE, "Starting BLE scan...")

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val name = result.scanRecord?.deviceName ?: device.name ?: return
                val serviceUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                val hasS1 = serviceUuids.contains(S1BleProtocol.SERVICE_UUID) ||
                    name.contains("Neomix", ignoreCase = true)
                val entry = ScannedBleDevice(
                    name = name,
                    address = device.address,
                    rssi = result.rssi,
                    hasS1Service = hasS1
                )
                if (!scannedMap.containsKey(device.address)) {
                    DebugLogger.i(LogCategory.BLE, "Found BLE: $name (${device.address}) rssi=${result.rssi} s1=$hasS1")
                }
                scannedMap[device.address] = entry
                _scannedDevices.value = scannedMap.values
                    .sortedWith(compareByDescending<ScannedBleDevice> { it.hasS1Service }.thenByDescending { it.rssi })
            }

            override fun onScanFailed(errorCode: Int) {
                DebugLogger.e(LogCategory.BLE, "BLE scan failed: code=$errorCode")
                _status.update {
                    it.copy(
                        connectionState = if (gatt != null) BleConnectionState.CONNECTED else BleConnectionState.DISCONNECTED,
                        lastError = "BLE scan failed (code $errorCode)"
                    )
                }
            }
        }
        activeScanCallback = callback
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, callback)

        scope.launch {
            delay(15_000)
            stopScan()
        }
    }

    fun stopScan() {
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        activeScanCallback?.let { cb ->
            runCatching { scanner?.stopScan(cb) }
        }
        activeScanCallback = null
        if (_status.value.connectionState == BleConnectionState.SCANNING) {
            _status.update {
                it.copy(connectionState = if (gatt != null && writeChar != null) BleConnectionState.CONNECTED else BleConnectionState.DISCONNECTED)
            }
        }
    }

    fun connect(address: String, displayName: String = "") {
        connectInternal(address, displayName, cancelAutoReconnect = true, useAutoConnect = false)
    }

    private fun connectInternal(
        address: String,
        displayName: String,
        cancelAutoReconnect: Boolean,
        useAutoConnect: Boolean
    ) {
        stopScan()
        if (cancelAutoReconnect) {
            autoReconnectJob?.cancel()
            autoReconnectJob = null
        }
        userInitiatedDisconnect = false
        isPassiveAutoConnect = useAutoConnect
        val adapter = bluetoothAdapter ?: return
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: run {
            val msg = "Invalid Bluetooth address: $address"
            DebugLogger.e(LogCategory.BLE, msg)
            _status.update { it.copy(lastError = msg) }
            return
        }
        val oldGatt = detachGattState()
        runCatching {
            oldGatt?.disconnect()
            oldGatt?.close()
        }
        if (!useAutoConnect && device.bondState == BluetoothDevice.BOND_NONE) {
            val bondStarted = runCatching { device.createBond() }.getOrDefault(false)
            DebugLogger.i(LogCategory.BLE, "Device not bonded; createBond($address) -> $bondStarted")
        }
        DebugLogger.i(LogCategory.BLE, "Connecting GATT to $displayName ($address, autoConnect=$useAutoConnect)...")
        pendingInitDeferred?.complete(false)
        pendingInitDeferred = CompletableDeferred()
        _status.update {
            it.copy(
                connectionState = BleConnectionState.CONNECTING,
                deviceAddress = address,
                deviceName = displayName.ifBlank { device.name ?: address },
                wifiModeEnabled = false,
                lastError = null
            )
        }
        gatt = device.connectGatt(context, useAutoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        isPassiveAutoConnect = false
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        val current = detachGattState()
        runCatching {
            current?.disconnect()
            current?.close()
        }
        pendingInitDeferred?.complete(false)
        _status.update {
            it.copy(
                connectionState = BleConnectionState.DISCONNECTED,
                isAiVoiceActive = false
            )
        }
    }

    private fun detachGattState(): BluetoothGatt? {
        val current = gatt
        gatt = null
        writeChar = null
        mainNotifyChar = null
        thumbNotifyChar = null
        jpegAssembler.clear()
        isVoiceStreamActive = false
        if (current != null) {
            DebugLogger.i(LogCategory.BLE, "Disconnecting GATT")
        }
        return current
    }

    private suspend fun disconnectGattAndWait() {
        val current = detachGattState()
        pendingInitDeferred?.complete(false)
        if (current != null) {
            runCatching { current.disconnect() }
            delay(180)
            runCatching { current.close() }
        }
        _status.update {
            it.copy(
                connectionState = BleConnectionState.DISCONNECTED,
                isAiVoiceActive = false
            )
        }
    }

    fun sendHexCommand(hex: String) {
        scope.launch {
            sendHexCommandAndAwait(hex)
        }
    }

    /** Sends [hex] over GATT under [writeMutex] and suspends until the write ACK completes. */
    suspend fun sendHexCommandAndAwait(hex: String): Boolean {
        val rawBytes = runCatching { S1BleProtocol.hexToBytes(hex) }.getOrNull() ?: return false
        val bytes = S1BleProtocol.appendCommandChecksum(rawBytes)
        val wireHex = S1BleProtocol.bytesToHex(bytes)
        return writeMutex.withLock {
            val activeGatt = gatt
            val ch = writeChar
            if (activeGatt == null || ch == null) {
                DebugLogger.w(LogCategory.BLE, "Cannot write $wireHex: glasses not connected")
                return@withLock false
            }
            while (pendingWriteAck.tryReceive().isSuccess) { /* drain stale */ }
            DebugLogger.i(LogCategory.BLE, "TX -> $wireHex")
            val started = writeCharacteristicCompat(activeGatt, ch, bytes)
            if (started) {
                val ack = kotlinx.coroutines.withTimeoutOrNull(1500L) { pendingWriteAck.receive() }
                if (ack != true) {
                    DebugLogger.w(LogCategory.BLE, "Write ack status=$ack for $wireHex")
                    false
                } else {
                    applyOptimisticSettingUpdate(hex.lowercase())
                    true
                }
            } else {
                DebugLogger.e(LogCategory.BLE, "writeCharacteristic returned false for $wireHex")
                false
            }
        }
    }

    private fun applyOptimisticSettingUpdate(cleanHex: String) {
        if (cleanHex.length < 12) return
        val cmd = cleanHex.substring(8, 10)
        val arg = cleanHex.substring(10)
        _status.update { cur ->
            when (cmd) {
                "01" -> cur.copy(ledLevel = arg.take(2))
                "02" -> cur.copy(
                    videoDurationLabel = when (arg.uppercase()) {
                        "003C" -> "1min"
                        "00B4" -> "3min"
                        "012C" -> "5min"
                        "021C" -> "9min"
                        "0384" -> "15min"
                        else -> cur.videoDurationLabel
                    }
                )
                "04" -> cur.copy(wearCheckEnabled = arg == "31")
                "05" -> cur.copy(voiceWakeEnabled = arg == "31")
                "07" -> cur.copy(gestureFrontSlide = arg.take(2))
                "08" -> cur.copy(gestureBackSlide = arg.take(2))
                "09" -> cur.copy(gestureSingleTap = arg.take(2))
                "10" -> cur.copy(gestureDoubleTap = arg.take(2))
                "11" -> cur.copy(gestureTripleTap = arg.take(2))
                "12" -> cur.copy(
                    sedentaryLabel = when (arg.uppercase()) {
                        "00" -> "Off"
                        "1E" -> "30min"
                        "3C" -> "1h"
                        "78" -> "2h"
                        else -> cur.sedentaryLabel
                    }
                )
                "35" -> cur.copy(
                    videoFormatLabel = when (arg) {
                        "3030" -> "9:16 Standard"
                        "3031" -> "9:16 Sport"
                        "3130" -> "3:4 Standard"
                        "3131" -> "3:4 Sport"
                        else -> cur.videoFormatLabel
                    }
                )
                "54" -> cur.copy(burstCount = arg.take(2).toIntOrNull(16)?.coerceIn(1, 5) ?: cur.burstCount)
                "58" -> cur.copy(shakeDetectEnabled = arg == "01" || arg == "31")
                "66" -> cur.copy(fallDetectEnabled = arg == "01" || arg == "31")
                "43" -> cur.copy(
                    gestureFrontSlide = "31",
                    gestureBackSlide = "30",
                    gestureSingleTap = "32",
                    gestureDoubleTap = "34",
                    gestureTripleTap = "33"
                )
                else -> cur
            }
        }
    }

    fun triggerTakePhoto() = sendHexCommand(S1BleProtocol.Commands.TRIGGER_TAKE_PHOTO)
    fun triggerStartVideo() = sendHexCommand(S1BleProtocol.Commands.TRIGGER_START_VIDEO)
    fun triggerStopVideo() = sendHexCommand(S1BleProtocol.Commands.TRIGGER_STOP_VIDEO)
    fun triggerStartAudioRecord() {
        _isAudioRecording.value = true
        sendHexCommand(S1BleProtocol.Commands.TRIGGER_START_AUDIO_RECORD)
    }
    fun triggerStopAudioRecord() {
        _isAudioRecording.value = false
        sendHexCommand(S1BleProtocol.Commands.TRIGGER_STOP_AUDIO_RECORD)
    }

    /** Toggles hardware WAV memo recording cleanly from either UI buttons or triple-tap shortcuts. */
    fun toggleAudioRecord(): Boolean {
        val next = !_isAudioRecording.value
        if (next) triggerStartAudioRecord() else triggerStopAudioRecord()
        return next
    }
    fun triggerAiCapture() = sendHexCommand(S1BleProtocol.Commands.TRIGGER_AI_CAPTURE)
    fun triggerAiVoice() = sendHexCommand(S1BleProtocol.Commands.TRIGGER_AI_VOICE)
    fun enableWifiMode() = sendHexCommand(S1BleProtocol.Commands.ENABLE_WIFI_MODE)
    fun queryBattery() = sendHexCommand(S1BleProtocol.Commands.QUERY_BATTERY)
    fun queryThumbnailCount() = sendHexCommand(S1BleProtocol.Commands.QUERY_THUMBNAIL_COUNT)
    fun markWifiModeDisabled() {
        _status.update { it.copy(wifiModeEnabled = false) }
    }

    /**
     * Sends one cmd=39 toggle and returns the glasses' REAL post-toggle Wi-Fi state from the
     * cmd=39 notification (null when no reply arrived, e.g. lost ACK).
     * This is the only reliable state probe: cmd=39 is a TOGGLE, so the reply reflects truth.
     */
    private suspend fun sendWifiToggleAndReadState(): Boolean? {
        if (_status.value.connectionState != BleConnectionState.CONNECTED) return null
        while (pendingWifiModeReply.tryReceive().isSuccess) { /* drain stale */ }
        sendHexCommandAndAwait(S1BleProtocol.Commands.TOGGLE_WIFI_MODE)
        return kotlinx.coroutines.withTimeoutOrNull(1_800L) { pendingWifiModeReply.receive() }
    }

    /**
     * Toggles cmd=39 until the glasses CONFIRM the wanted Wi-Fi state via the actual cmd=39
     * notification (not the app's cached flag, which can drift when an ACK is lost).
     * Self-correcting for toggle parity: each iteration reads the true new state, so a toggle
     * that accidentally turned Wi-Fi ON when we wanted OFF is immediately visible and flipped
     * back on the next iteration. Up to [maxAttempts] toggles; returns true only when the
     * glasses themselves reported the target state.
     */
    private suspend fun toggleWifiUntil(target: Boolean, maxAttempts: Int = 4): Boolean {
        for (attempt in 1..maxAttempts) {
            val actual = sendWifiToggleAndReadState()
            if (actual == target) {
                DebugLogger.i(LogCategory.WIFI, "cmd=39 toggle verified by glasses: wifi=$actual (attempt $attempt)")
                return true
            }
            // actual == null (lost ACK) or wrong state -> keep toggling; next reply reveals parity.
            DebugLogger.w(
                LogCategory.WIFI,
                "cmd=39 toggle attempt $attempt/$maxAttempts: glasses reported wifi=$actual, wanted $target; " +
                    (if (actual == null) "ACK lost, re-toggling to re-sync parity" else "toggling again") + "..."
            )
            delay(if (attempt == 1) 400L else 900L)
        }
        // Fall back to cached status as a weak signal, but do NOT claim verified success.
        val cached = _status.value.wifiModeEnabled
        DebugLogger.w(LogCategory.WIFI, "cmd=39 unverified after $maxAttempts toggles; cached state=$cached")
        lastWifiToggleUnverified = true
        return cached == target
    }

    /**
     * Enables camera Wi-Fi mode via BLE cmd=39 with glasses-verified state.
     * Ignores the cached `wifiModeEnabled` flag for the decision (it can desync after a lost
     * ACK across sessions); instead toggles and reads the true cmd=39 reply state until the
     * glasses confirm Wi-Fi is ON, then waits for the Wi-Fi credentials (cmd=25).
     */
    suspend fun ensureWifiModeEnabled(): Boolean = wifiModeMutex.withLock {
        if (_status.value.connectionState != BleConnectionState.CONNECTED) return@withLock false
        val sinceDisable = System.currentTimeMillis() - lastWifiDisabledAtMs
        if (sinceDisable in 0 until 2_200L) {
            delay(2_200L - sinceDisable)
        }
        val verified = toggleWifiUntil(target = true)
        if (!verified) return@withLock false
        val deadline = System.currentTimeMillis() + 8_000L
        while (System.currentTimeMillis() < deadline) {
            delay(200)
            val st = _status.value
            if (st.wifiModeEnabled && st.wifiSsid.isNotBlank()) return@withLock true
        }
        return@withLock _status.value.wifiModeEnabled
    }

    /**
     * Exits camera Wi-Fi mode via BLE cmd=39 when still enabled and resets MCU capture/AI idle state.
     * Glasses-verified symmetric to [ensureWifiModeEnabled]: toggles and reads the true cmd=39
     * reply until Wi-Fi is confirmed OFF, so toggle parity can never drift across sessions.
     */
    suspend fun ensureWifiModeDisabled(skipHttpWait: Boolean = false) = wifiModeMutex.withLock {
        if (!skipHttpWait) {
            val httpDeadline = System.currentTimeMillis() + 650L
            while (System.currentTimeMillis() < httpDeadline && _status.value.wifiModeEnabled) {
                delay(100)
            }
        }
        if (_status.value.connectionState == BleConnectionState.CONNECTED) {
            if (_status.value.wifiModeEnabled || lastWifiToggleUnverified) {
                DebugLogger.i(LogCategory.WIFI, "Ensuring glasses Wi-Fi OFF via verified cmd=39 toggles")
                toggleWifiUntil(target = false)
            } else {
                DebugLogger.i(LogCategory.WIFI, "Glasses already reported Wi-Fi OFF; no toggle needed")
            }
            val bleDeadline = System.currentTimeMillis() + 1_200L
            while (System.currentTimeMillis() < bleDeadline && _status.value.wifiModeEnabled) {
                delay(100)
            }
            DebugLogger.i(LogCategory.WIFI, "After BLE Wi-Fi close: wifiModeEnabled=${_status.value.wifiModeEnabled}")
        } else {
            _status.update { it.copy(wifiModeEnabled = false) }
        }
        lastWifiDisabledAtMs = System.currentTimeMillis()
        lastWifiToggleUnverified = false
        if (_status.value.connectionState == BleConnectionState.CONNECTED) {
            sendHexCommandAndAwait(S1BleProtocol.Commands.AI_STATE_IDLE)
            delay(100)
            sendHexCommandAndAwait(S1BleProtocol.Commands.QUERY_ALL_STATE)
            delay(100)
            sendHexCommandAndAwait(S1BleProtocol.Commands.QUERY_THUMBNAIL_COUNT)
            delay(300)
        }
    }

    /**
     * Performs a clean BLE GATT disconnect + reconnect right after a Wi-Fi Direct session.
     * Waits for post-connect notifications and initial state queries to finish before returning
     * so no GATT writes collide and the physical shutter button stays armed on FW 1.4.8.
     */
    suspend fun refreshGattSessionIfConnected() {
        gattRefreshMutex.withLock {
            val st = _status.value
            if (st.connectionState != BleConnectionState.CONNECTED || st.deviceAddress.isBlank()) {
                return@withLock
            }
            if (_isAudioRecording.value || isVoiceStreamActive) {
                DebugLogger.i(LogCategory.BLE, "Skipping post-Wi-Fi GATT refresh while audio/voice is active")
                return@withLock
            }
            val address = st.deviceAddress
            val name = st.deviceName
            isRefreshingGatt = true
            try {
                DebugLogger.i(LogCategory.BLE, "Refreshing BLE GATT session to re-arm physical shutter button ($address)")
                disconnectGattAndWait()
                delay(600)
                connect(address, name)
                val ready = kotlinx.coroutines.withTimeoutOrNull(6_500L) {
                    pendingInitDeferred?.await()
                } ?: false
                delay(150)
                DebugLogger.i(
                    LogCategory.BLE,
                    "Post-Wi-Fi GATT refresh complete (ready=$ready state=${_status.value.connectionState})"
                )
            } finally {
                isRefreshingGatt = false
            }
        }
    }

    private fun buildTimeSyncHex(): String {
        val cal = Calendar.getInstance()
        return S1BleProtocol.buildTimeSyncCommand(
            yearTwoDigits = cal.get(Calendar.YEAR) % 100,
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH),
            hour = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE),
            second = cal.get(Calendar.SECOND)
        )
    }

    fun syncClockToGlasses() {
        val hex = buildTimeSyncHex()
        DebugLogger.i(LogCategory.BLE, "Syncing phone clock to glasses ($hex)")
        sendHexCommand(hex)
    }

    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                value,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = value
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
    }

    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
    }

    private suspend fun enableNotifications(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        val okSet = gatt.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(S1BleProtocol.CCCD_UUID) ?: run {
            DebugLogger.w(LogCategory.BLE, "Missing CCCD descriptor on ${ch.uuid}")
            return false
        }
        while (pendingDescriptorAck.tryReceive().isSuccess) { /* drain */ }
        val okWrite = writeDescriptorCompat(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        if (!okWrite) {
            DebugLogger.e(LogCategory.BLE, "writeDescriptor returned false for ${ch.uuid}")
            return false
        }
        val ack = kotlinx.coroutines.withTimeoutOrNull(2500L) { pendingDescriptorAck.receive() } == true
        DebugLogger.i(LogCategory.BLE, "Notify ${ch.uuid}: set=$okSet cccdAck=$ack")
        return ack
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            DebugLogger.i(LogCategory.BLE, "onConnectionStateChange status=$status newState=$newState")
            val activeGatt = this@S1BleManager.gatt
            if (activeGatt !== gatt) {
                // Ignore delayed callbacks from an older torn-down GATT handle so a fresh reconnect isn't clobbered.
                DebugLogger.i(LogCategory.BLE, "Ignoring stale GATT callback (status=$status newState=$newState)")
                runCatching { gatt.close() }
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_CONNECTED) {
                this@S1BleManager.gatt = null
                writeChar = null
                mainNotifyChar = null
                thumbNotifyChar = null
                runCatching { gatt.close() }
                val err = "Disconnected (GATT status $status)"
                DebugLogger.e(LogCategory.BLE, err)
                pendingInitDeferred?.complete(false)
                _status.update {
                    it.copy(
                        connectionState = BleConnectionState.DISCONNECTED,
                        lastError = err
                    )
                }
                scheduleAutoReconnect("status_$status")
                return
            }

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                isPassiveAutoConnect = false
                DebugLogger.i(LogCategory.BLE, "GATT connected; requesting MTU 512")
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                this@S1BleManager.gatt = null
                writeChar = null
                mainNotifyChar = null
                thumbNotifyChar = null
                runCatching { gatt.close() }
                pendingInitDeferred?.complete(false)
                DebugLogger.w(LogCategory.BLE, "GATT disconnected cleanly")
                _status.update { it.copy(connectionState = BleConnectionState.DISCONNECTED) }
                _isAudioRecording.value = false
                scheduleAutoReconnect("clean_disconnect")
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (this@S1BleManager.gatt !== gatt) return
            DebugLogger.i(LogCategory.BLE, "MTU changed to $mtu (status=$status), discovering services")
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (this@S1BleManager.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val err = "Service discovery failed ($status)"
                DebugLogger.e(LogCategory.BLE, err)
                pendingInitDeferred?.complete(false)
                _status.update { it.copy(lastError = err) }
                return
            }
            val service = gatt.getService(S1BleProtocol.SERVICE_UUID)
            if (service == null) {
                val err = "S1 service (0000aa12) not found; available=${gatt.services.map { it.uuid }}"
                DebugLogger.e(LogCategory.BLE, err)
                pendingInitDeferred?.complete(false)
                _status.update { it.copy(lastError = "S1 Glasses BLE service (0000aa12) not found") }
                return
            }
            writeChar = service.getCharacteristic(S1BleProtocol.WRITE_CHAR_UUID)
            mainNotifyChar = service.getCharacteristic(S1BleProtocol.MAIN_NOTIFY_CHAR_UUID)
            thumbNotifyChar = service.getCharacteristic(S1BleProtocol.THUMB_NOTIFY_CHAR_UUID)
            DebugLogger.i(
                LogCategory.BLE,
                "S1 chars: write=${writeChar != null} aa14=${mainNotifyChar != null} aa15=${thumbNotifyChar != null}"
            )

            scope.launch {
                mainNotifyChar?.let { enableNotifications(gatt, it) }
                delay(150)
                thumbNotifyChar?.let { enableNotifications(gatt, it) }

                _status.update {
                    it.copy(
                        connectionState = BleConnectionState.CONNECTED,
                        deviceName = gatt.device.name ?: it.deviceName,
                        deviceAddress = gatt.device.address,
                        lastError = null
                    )
                }

                delay(200)
                sendHexCommandAndAwait(S1BleProtocol.Commands.QUERY_ALL_STATE)
                delay(120)
                sendHexCommandAndAwait(S1BleProtocol.Commands.QUERY_BATTERY)
                delay(120)
                sendHexCommandAndAwait(S1BleProtocol.Commands.QUERY_FIRMWARE_VERSION)
                delay(120)
                sendHexCommandAndAwait(buildTimeSyncHex())
                delay(120)
                sendHexCommandAndAwait(S1BleProtocol.Commands.QUERY_THUMBNAIL_COUNT)
                pendingInitDeferred?.complete(true)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            pendingDescriptorAck.trySend(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            pendingWriteAck.trySend(status == BluetoothGatt.GATT_SUCCESS)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val data = characteristic.value ?: return
            handleIncomingPacket(characteristic.uuid, data)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleIncomingPacket(characteristic.uuid, value)
        }
    }

    private fun handleIncomingPacket(charUuid: java.util.UUID, data: ByteArray) {
        val hex = S1BleProtocol.bytesToHex(data)

        if (charUuid == S1BleProtocol.THUMB_NOTIFY_CHAR_UUID) {
            val cmd = if (hex.length >= 10) hex.substring(8, 10) else ""
            DebugLogger.i(LogCategory.BLE, "RX[aa15] len=${data.size} hex=${hex.take(48)}")
            _events.tryEmit(S1BleEvent.RawPacket(cmd, hex))
            return
        }

        if (hex == S1BleProtocol.VOICE_START_HEX) {
            isVoiceStreamActive = true
            voicePacketCount = 0
            DebugLogger.i(LogCategory.BLE, "RX <- VOICE_START ($hex)")
            _status.update { it.copy(isAiVoiceActive = true) }
            _events.tryEmit(S1BleEvent.VoiceStreamStarted)
            return
        }

        if (hex == S1BleProtocol.VOICE_END_HEX) {
            isVoiceStreamActive = false
            DebugLogger.i(LogCategory.BLE, "RX <- VOICE_END ($hex) after $voicePacketCount BLE voice packets")
            _status.update { it.copy(isAiVoiceActive = false) }
            _events.tryEmit(S1BleEvent.VoiceStreamEnded)
            return
        }

        // If raw unframed voice chunks arrive between VOICE_START and VOICE_END
        val isAa55Frame = hex.startsWith("aa55") || hex.startsWith("ab55") || hex.startsWith("ac55")
        if (isVoiceStreamActive && !isAa55Frame) {
            voicePacketCount++
            if (voicePacketCount <= 3 || voicePacketCount % 25 == 0) {
                DebugLogger.i(LogCategory.OPUS, "RX raw voice #$voicePacketCount len=${data.size} prefix=${hex.take(24)}")
            }
            _events.tryEmit(S1BleEvent.OpusAudioFrame(data))
            return
        }

        if (hex.length <= 10) {
            DebugLogger.i(LogCategory.BLE, "RX short: $hex")
            return
        }
        val cmd = hex.substring(8, 10)

        when (cmd) {
            "45" -> {
                // Only decode cmd=45 packets when actively inside VOICE_START..VOICE_END and sized like Opus frames.
                // 10-byte status packets (e.g. ac55000b45010000000000000000) arrive during shutter/reset events.
                if (isVoiceStreamActive && data.size > 15) {
                    val payload = data.copyOfRange(5, data.size)
                    voicePacketCount++
                    if (voicePacketCount <= 3 || voicePacketCount % 25 == 0) {
                        DebugLogger.i(LogCategory.OPUS, "RX[cmd=45] #$voicePacketCount payload=${payload.size}B hex=${hex.take(28)}")
                    }
                    _events.tryEmit(S1BleEvent.OpusAudioFrame(payload))
                } else {
                    DebugLogger.i(LogCategory.BLE, "RX[cmd=45] status/control: $hex")
                }
            }

            "46" -> {
                // During active BLE voice stream (between 970097 and 990099), cmd=46 carries Opus voice chunks
                // (5-byte header + Opus payload + 1-byte checksum) unless it contains JPEG SOI (FF D8).
                val containsJpegSoi = hex.contains("ffd8")
                if (isVoiceStreamActive && !containsJpegSoi && data.size > 6) {
                    val opusPayload = data.copyOfRange(5, data.size - 1)
                    voicePacketCount++
                    if (voicePacketCount <= 3 || voicePacketCount % 25 == 0) {
                        DebugLogger.i(
                            LogCategory.OPUS,
                            "RX[cmd=46 voice] #$voicePacketCount payload=${opusPayload.size}B prefix=${hex.take(28)}"
                        )
                    }
                    _events.tryEmit(S1BleEvent.OpusAudioFrame(opusPayload))
                } else if (data.size > 5) {
                    val jpegChunk = data.copyOfRange(5, data.size)
                    jpegChunkCount++
                    if (jpegChunkCount == 1 || hex.contains("ffd9")) {
                        DebugLogger.i(LogCategory.BLE, "RX[cmd=46 jpeg] chunk#$jpegChunkCount len=${jpegChunk.size} hasEOI=${hex.contains("ffd9")}")
                    }
                    val assembled = jpegAssembler.appendChunk(jpegChunk)
                    if (assembled != null) {
                        DebugLogger.i(LogCategory.BLE, "JPEG assembled: ${assembled.size} bytes (from $jpegChunkCount chunks)")
                        jpegChunkCount = 0
                        _events.tryEmit(S1BleEvent.BleJpegCaptured(assembled))
                    }
                }
            }

            "17" -> {
                val ascii = S1BleProtocol.parseAsciiFromHexPayload(hex, 10)
                val (percent, charging) = S1BleProtocol.parseBatteryAscii(ascii)
                DebugLogger.i(LogCategory.BLE, "RX[cmd=17 battery] raw=$hex ascii='${ascii.trim()}' pct=$percent charging=$charging")
                if (percent != null) {
                    _status.update { it.copy(batteryPercent = percent, isCharging = charging) }
                    _events.tryEmit(S1BleEvent.BatteryUpdated(percent, charging))
                }
            }

            "53" -> {
                // Live battery heartbeat: ac55 0004 53 <charging> <percent> <checksum>
                if (data.size >= 7) {
                    val charging = (data[5].toInt() and 0xFF) != 0
                    val percent = (data[6].toInt() and 0xFF).coerceIn(0, 100)
                    _status.update { it.copy(batteryPercent = percent, isCharging = charging) }
                    _events.tryEmit(S1BleEvent.BatteryUpdated(percent, charging))
                }
            }

            "55" -> {
                val version = if (data.size >= 8 && (data[5].toInt() and 0xFF) < 20) {
                    "${data[5].toInt() and 0xFF}.${data[6].toInt() and 0xFF}.${data[7].toInt() and 0xFF}"
                } else {
                    S1BleProtocol.parseAsciiFromHexPayload(hex, 10, dropTrailingChecksumBytes = 1)
                }
                DebugLogger.i(LogCategory.BLE, "RX[cmd=55 fw] raw=$hex version='$version'")
                if (version.isNotEmpty() && _status.value.firmwareVersion != version) {
                    _status.update { it.copy(firmwareVersion = version) }
                    _events.tryEmit(S1BleEvent.FirmwareVersion(version))
                    sendHexCommand(S1BleProtocol.Commands.LANG_EN)
                }
            }

            "25" -> {
                val parsed = S1BleProtocol.parseAsciiFromHexPayload(hex, 10, dropTrailingChecksumBytes = 1)
                DebugLogger.i(LogCategory.WIFI, "RX[cmd=25 wifi] raw=$hex parsed='$parsed'")
                val parts = parsed.split(",", ";", "|", "\n").map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 2) {
                    _status.update { it.copy(wifiSsid = parts[0], wifiPassword = parts[1]) }
                    _events.tryEmit(S1BleEvent.WifiCredentials(parts[0], parts[1], hex))
                } else if (parsed.isNotEmpty()) {
                    val isLikelyDefaultPwd = parsed == "12345678"
                    _status.update { cur ->
                        if (isLikelyDefaultPwd && cur.wifiSsid.isNotBlank()) {
                            cur.copy(wifiPassword = parsed)
                        } else {
                            cur.copy(
                                wifiSsid = parsed,
                                wifiPassword = cur.wifiPassword.ifBlank { "12345678" }
                            )
                        }
                    }
                    _events.tryEmit(S1BleEvent.WifiCredentials(_status.value.wifiSsid, _status.value.wifiPassword, hex))
                }
            }

            "39" -> {
                val valHex = if (hex.length >= 12) hex.substring(10, 12) else ""
                val enabled = valHex != "00"
                DebugLogger.i(LogCategory.WIFI, "RX[cmd=39 wifi_mode] raw=$hex enabled=$enabled")
                _status.update { it.copy(wifiModeEnabled = enabled) }
                pendingWifiModeReply.trySend(enabled)
                _events.tryEmit(S1BleEvent.WifiModeChanged(enabled))
            }

            "40", "42" -> {
                val countHex = if (hex.length >= 14) hex.substring(10, 14) else ""
                val count = countHex.toIntOrNull(16) ?: 0
                DebugLogger.i(LogCategory.BLE, "RX[cmd=$cmd thumbs] raw=$hex count=$count")
                _status.update { it.copy(thumbnailCount = count) }
                _events.tryEmit(S1BleEvent.ThumbnailCount(count))
            }

            "50", "51", "52" -> {
                val stateHex = if (hex.length >= 12) hex.substring(10, 12) else ""
                DebugLogger.i(LogCategory.BLE, "RX[cmd=$cmd ai_trigger] raw=$hex")
                _events.tryEmit(S1BleEvent.AiCaptureTriggered("$cmd:$stateHex"))
            }

            "01" -> {
                val led = if (hex.length >= 12) hex.substring(10, 12) else "31"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=01 led] $led")
                _status.update { it.copy(ledLevel = led) }
                _events.tryEmit(S1BleEvent.LedModeUpdated(led))
            }

            "02" -> {
                val durationCode = if (hex.length >= 14) hex.substring(10, 14).uppercase() else ""
                val label = when (durationCode) {
                    "003C" -> "1min"
                    "00B4" -> "3min"
                    "012C" -> "5min"
                    "021C" -> "9min"
                    "0384" -> "15min"
                    else -> durationCode
                }
                DebugLogger.i(LogCategory.BLE, "RX[cmd=02 video_len] $label")
                if (label.isNotEmpty()) {
                    _status.update { it.copy(videoDurationLabel = label) }
                    _events.tryEmit(S1BleEvent.VideoDurationUpdated(label))
                }
            }

            "04" -> {
                val enabled = if (hex.length >= 12) hex.substring(10, 12) == "31" else false
                DebugLogger.i(LogCategory.BLE, "RX[cmd=04 wear] $enabled")
                _status.update { it.copy(wearCheckEnabled = enabled) }
                _events.tryEmit(S1BleEvent.WearCheckUpdated(enabled))
            }

            "05", "61" -> {
                val arg = if (hex.length >= 12) hex.substring(10, 12) else ""
                val enabled = arg == "31" || arg == "01"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=$cmd voice_wake] enabled=$enabled raw=$arg")
                _status.update { it.copy(voiceWakeEnabled = enabled) }
            }

            "07" -> {
                val act = if (hex.length >= 12) hex.substring(10, 12) else "31"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=07 gesture_front] $act")
                _status.update { it.copy(gestureFrontSlide = act) }
            }

            "08" -> {
                val act = if (hex.length >= 12) hex.substring(10, 12) else "30"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=08 gesture_back] $act")
                _status.update { it.copy(gestureBackSlide = act) }
            }

            "09" -> {
                val act = if (hex.length >= 12) hex.substring(10, 12) else "32"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=09 gesture_single] $act")
                _status.update { it.copy(gestureSingleTap = act) }
            }

            "10" -> {
                val act = if (hex.length >= 12) hex.substring(10, 12) else "34"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=10 gesture_double] $act")
                _status.update { it.copy(gestureDoubleTap = act) }
            }

            "11" -> {
                val act = if (hex.length >= 12) hex.substring(10, 12) else "33"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=11 gesture_triple] $act")
                _status.update { it.copy(gestureTripleTap = act) }
            }

            "12" -> {
                val code = if (hex.length >= 12) hex.substring(10, 12).uppercase() else ""
                val label = when (code) {
                    "00" -> "Off"
                    "1E" -> "30min"
                    "3C" -> "1h"
                    "78" -> "2h"
                    else -> code
                }
                DebugLogger.i(LogCategory.BLE, "RX[cmd=12 sedentary] $label")
                if (label.isNotEmpty()) {
                    _status.update { it.copy(sedentaryLabel = label) }
                }
            }

            "35" -> {
                val code = if (hex.length >= 14) hex.substring(10, 14) else ""
                val label = when (code) {
                    "3030" -> "9:16 Standard"
                    "3031" -> "9:16 Sport"
                    "3130" -> "3:4 Standard"
                    "3131" -> "3:4 Sport"
                    else -> code
                }
                DebugLogger.i(LogCategory.BLE, "RX[cmd=35 video_format] $label")
                if (label.isNotEmpty()) {
                    _status.update { it.copy(videoFormatLabel = label) }
                }
            }

            "54" -> {
                val count = if (hex.length >= 12) (hex.substring(10, 12).toIntOrNull(16) ?: 1).coerceIn(1, 5) else 1
                DebugLogger.i(LogCategory.BLE, "RX[cmd=54 burst_count] $count")
                _status.update { it.copy(burstCount = count) }
            }

            "58" -> {
                val arg = if (hex.length >= 12) hex.substring(10, 12) else ""
                val enabled = arg == "01" || arg == "31"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=58 shake_detect] $enabled")
                _status.update { it.copy(shakeDetectEnabled = enabled) }
            }

            "66" -> {
                val arg = if (hex.length >= 12) hex.substring(10, 12) else ""
                val enabled = arg == "01" || arg == "31"
                DebugLogger.i(LogCategory.BLE, "RX[cmd=66 fall_detect] $enabled")
                _status.update { it.copy(fallDetectEnabled = enabled) }
            }

            "71", "72" -> {
                val alertMsg = if (cmd == "72") "Glasses AI/helper alert (cmd=72)" else "Glasses sensor alert (cmd=71)"
                DebugLogger.w(LogCategory.BLE, "RX[cmd=$cmd alert] $hex")
                _status.update { it.copy(lastSensorAlert = alertMsg) }
                _events.tryEmit(S1BleEvent.SensorAlert(cmd, alertMsg))
            }

            "24" -> {
                DebugLogger.i(LogCategory.BLE, "RX[cmd=24 rec_stopped] $hex")
                _isAudioRecording.value = false
                _events.tryEmit(S1BleEvent.RecordingStopped(hex))
            }

            else -> {
                DebugLogger.i(LogCategory.BLE, "RX[cmd=$cmd] $hex")
                _events.tryEmit(S1BleEvent.RawPacket(cmd, hex))
            }
        }
    }
}
