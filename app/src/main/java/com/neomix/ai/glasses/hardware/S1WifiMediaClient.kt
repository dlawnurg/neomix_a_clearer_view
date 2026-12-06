package com.neomix.ai.glasses.hardware

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.os.PatternMatcher
import androidx.core.content.ContextCompat
import com.neomix.ai.glasses.util.DebugLogger
import com.neomix.ai.glasses.util.LogCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlin.coroutines.resume

data class GlassesMediaItem(
    val name: String,
    val remoteUrl: String,
    val isVideo: Boolean,
    val isAudio: Boolean = false,
    val localFile: File? = null
)

sealed interface WifiSyncState {
    data object Idle : WifiSyncState
    data class Connecting(val ssid: String) : WifiSyncState
    data object Connected : WifiSyncState
    data class Syncing(val message: String) : WifiSyncState
    data class Error(val message: String) : WifiSyncState
}

/**
 * Communicates with the S1 Glasses local Wi-Fi Direct (`WifiP2pManager`) / Wi-Fi HTTP server.
 * Supports Wi-Fi Direct P2P pairing (used by `Neomix-A1-wI-*` firmware), Android 10+
 * `WifiNetworkSpecifier` fallback, and pre-connected LAN access.
 */
class S1WifiMediaClient(private val context: Context) {

    companion object {
        const val BASE_URL = "http://192.168.49.207"
        private val FALLBACK_HOSTS = listOf(
            "http://192.168.49.207",
            "http://192.168.49.1",
            "http://192.168.1.1",
            "http://192.168.43.1"
        )
        private val MEDIA_DIRS = listOf(
            "DCIM/100HUNTI/",
            "CARDV/PHOTO/",
            "CARDV/MOVI/",
            "Novatek/Photo/",
            "Novatek/Movie/"
        )
    }

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiP2pManager: WifiP2pManager? by lazy {
        context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    }
    private var p2pChannel: WifiP2pManager.Channel? = null

    private val _syncState = MutableStateFlow<WifiSyncState>(WifiSyncState.Idle)
    val syncState: StateFlow<WifiSyncState> = _syncState.asStateFlow()

    private val _remoteMedia = MutableStateFlow<List<GlassesMediaItem>>(emptyList())
    val remoteMedia: StateFlow<List<GlassesMediaItem>> = _remoteMedia.asStateFlow()

    private val _localMedia = MutableStateFlow<List<GlassesMediaItem>>(emptyList())
    val localMedia: StateFlow<List<GlassesMediaItem>> = _localMedia.asStateFlow()

    private var activeNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var boundNetwork: Network? = null
    val sessionMutex = Mutex()
    private val p2pConnectMutex = Mutex()
    @Volatile
    private var p2pGroupOwnerIp: String? = null
    @Volatile
    private var lastConnectedHost: String = BASE_URL
    @Volatile
    private var lastBoundP2pIp: String? = null

    /** Returns true when a bound P2P network or local 192.168.49.x P2P interface is currently active. */
    fun isP2pConnected(): Boolean =
        boundNetwork != null || (p2pGroupOwnerIp != null && findLocalP2pAddress() != null)

    private var client: OkHttpClient = buildClient(null)

    private val mediaDir: File
        get() = File(context.filesDir, "glasses_media").apply { mkdirs() }

    init {
        refreshLocalMedia()
    }

    fun setSyncError(message: String) {
        DebugLogger.e(LogCategory.WIFI, message)
        _syncState.value = WifiSyncState.Error(message)
    }

    fun setSyncStatus(message: String) {
        DebugLogger.i(LogCategory.WIFI, message)
        _syncState.value = WifiSyncState.Syncing(message)
    }

    private fun buildClient(network: Network?, localP2pAddr: Inet4Address? = null): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            // Tiny Novatek camera httpd servers handle Connection: close cleanly instead of holding keep-alive slots hostage
            .addNetworkInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("Connection", "close")
                        .build()
                )
            }
        if (network != null) {
            builder.socketFactory(network.socketFactory)
        } else if (localP2pAddr != null) {
            builder.socketFactory(LocalBindSocketFactory(localP2pAddr))
        }
        return builder.build()
    }

    /**
     * Binds sockets targeting the 192.168.49.x P2P subnet to the local p2p interface IP
     * so Android does not route them out over wlan0 when ConnectivityManager omits p2p networks.
     */
    private class LocalBindSocketFactory(private val localAddr: Inet4Address) : SocketFactory() {
        private val delegate = getDefault()

        /**
         * Binds the socket to the P2P interface and FAILS LOUDLY when the local IP no longer
         * exists (stale P2P group). Silently ignoring a failed bind made sockets fall back to
         * the default route (home Wi-Fi), which can never reach the glasses -> 6s timeouts.
         */
        private fun prepare(s: Socket): Socket {
            s.bind(InetSocketAddress(localAddr, 0))
            return s
        }

        override fun createSocket(): Socket = prepare(delegate.createSocket())

        override fun createSocket(host: String, port: Int): Socket =
            delegate.createSocket(host, port, localAddr, 0)

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            delegate.createSocket(host, port, localHost, localPort)

        override fun createSocket(host: InetAddress, port: Int): Socket =
            delegate.createSocket(host, port, localAddr, 0)

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            delegate.createSocket(address, port, localAddress, localPort)
    }

    /**
     * Connects to the glasses over Wi-Fi Direct (`WifiP2pManager`), matching [targetName]
     * (e.g. `Neomix-A1-wI-XXXX` reported by BLE `cmd=25`).
     */
    @SuppressLint("MissingPermission")
    suspend fun connectViaWifiP2p(targetName: String, forceFresh: Boolean = false): Boolean =
        p2pConnectMutex.withLock {
            connectViaWifiP2pLocked(targetName, forceFresh)
        }

    @SuppressLint("MissingPermission")
    private suspend fun connectViaWifiP2pLocked(targetName: String, forceFresh: Boolean): Boolean {
        val manager = wifiP2pManager
        if (manager == null) {
            setSyncError("Wi-Fi Direct (WifiP2pManager) is unavailable on this device.")
            return false
        }
        val channel = p2pChannel ?: manager.initialize(
            context.applicationContext,
            Looper.getMainLooper()
        ) {
            DebugLogger.w(LogCategory.WIFI, "Wi-Fi P2P channel disconnected")
            p2pChannel = null
        }.also { p2pChannel = it }

        if (channel == null) {
            setSyncError("Failed to initialize Wi-Fi P2P channel.")
            return false
        }

        // Fast-path: check if an existing P2P group is active AND actually reachable on port 80
        val existingInfo = queryConnectionInfo(manager, channel)
        if (existingInfo != null && existingInfo.groupFormed) {
            val goIp = existingInfo.groupOwnerAddress?.hostAddress
            val localP2p = findLocalP2pAddress()
            val probeIp = goIp?.takeIf { !existingInfo.isGroupOwner } ?: "192.168.49.207"
            if (!forceFresh && localP2p != null && isTcpReachable(probeIp, 80, localP2p)) {
                DebugLogger.i(
                    LogCategory.WIFI,
                    "Existing Wi-Fi P2P group verified reachable ($probeIp:80 via ${localP2p.hostAddress})"
                )
                p2pGroupOwnerIp = goIp
                bindBestP2pNetworkIfPresent()
                _syncState.value = WifiSyncState.Connected
                return true
            } else {
                DebugLogger.w(
                    LogCategory.WIFI,
                    "Existing Wi-Fi P2P group stale/unreachable (goIp=$goIp localP2p=${localP2p?.hostAddress} forceFresh=$forceFresh); resetting group..."
                )
                removeGroupAndWait(manager, channel)
            }
        }

        // Clear any leftover discovery or stalled INVITED connection request before starting fresh
        runCatching { manager.stopPeerDiscovery(channel, null) }
        runCatching { manager.cancelConnect(channel, null) }
        delay(200)

        val label = targetName.ifBlank { "Neomix" }
        DebugLogger.i(LogCategory.WIFI, "Starting Wi-Fi Direct discovery for '$label'...")
        _syncState.value = WifiSyncState.Connecting("P2P: $label")

        val connected = withTimeoutOrNull(25_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val connectStarted = AtomicBoolean(false)
                val finished = AtomicBoolean(false)
                var receiver: BroadcastReceiver? = null

                fun finish(ok: Boolean, errMsg: String? = null) {
                    if (!finished.compareAndSet(false, true)) return
                    receiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
                    receiver = null
                    runCatching { manager.stopPeerDiscovery(channel, null) }
                    if (!ok && connectStarted.get()) {
                        runCatching { manager.cancelConnect(channel, null) }
                    }
                    if (ok) {
                        bindBestP2pNetworkIfPresent()
                        _syncState.value = WifiSyncState.Connected
                    } else if (errMsg != null) {
                        setSyncError(errMsg)
                    }
                    if (cont.isActive) cont.resume(ok)
                }

                fun handleP2pInfo(info: WifiP2pInfo?) {
                    if (info == null || !info.groupFormed) return
                    val goIp = info.groupOwnerAddress?.hostAddress
                    p2pGroupOwnerIp = goIp
                    DebugLogger.i(
                        LogCategory.WIFI,
                        "Wi-Fi P2P group formed! isGroupOwner=${info.isGroupOwner} groupOwnerIp=$goIp"
                    )
                    logP2pInterfaces()
                    finish(true)
                }

                fun inspectPeers(peers: Collection<WifiP2pDevice>) {
                    val summary = peers.joinToString { "${it.deviceName}[${it.deviceAddress},s=${it.status}]" }
                        .ifEmpty { "none" }
                    DebugLogger.i(LogCategory.WIFI, "Wi-Fi P2P peers (${peers.size}): $summary")
                    val matched = peers.firstOrNull { dev ->
                        targetName.isNotBlank() && dev.deviceName.equals(targetName, ignoreCase = true)
                    } ?: peers.firstOrNull { dev ->
                        targetName.isNotBlank() && dev.deviceName.contains(targetName, ignoreCase = true)
                    } ?: peers.firstOrNull { dev ->
                        dev.deviceName.contains("neomix", ignoreCase = true) ||
                            dev.deviceName.contains("-wI-", ignoreCase = true)
                    } ?: return

                    if (!connectStarted.compareAndSet(false, true)) return
                    DebugLogger.i(
                        LogCategory.WIFI,
                        "Connecting Wi-Fi P2P to '${matched.deviceName}' (${matched.deviceAddress})..."
                    )
                    _syncState.value = WifiSyncState.Connecting("P2P: ${matched.deviceName}")
                    val config = WifiP2pConfig().apply {
                        deviceAddress = matched.deviceAddress
                        wps.setup = WpsInfo.PBC
                    }
                    try {
                        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                DebugLogger.i(LogCategory.WIFI, "WifiP2pManager.connect initiated; waiting for group...")
                            }

                            override fun onFailure(reason: Int) {
                                DebugLogger.e(LogCategory.WIFI, "WifiP2pManager.connect failed reason=$reason")
                                connectStarted.set(false)
                            }
                        })
                    } catch (se: SecurityException) {
                        finish(false, "Missing Nearby Wi-Fi / Location permission for Wi-Fi P2P: ${se.message}")
                    }
                }

                val br = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        when (intent.action) {
                            WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                                val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                                DebugLogger.i(
                                    LogCategory.WIFI,
                                    "WIFI_P2P_STATE_CHANGED enabled=${state == WifiP2pManager.WIFI_P2P_STATE_ENABLED}"
                                )
                                if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                                    finish(false, "Phone Wi-Fi is disabled. Turn Wi-Fi on and retry.")
                                }
                            }
                            WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                                try {
                                    manager.requestPeers(channel) { list ->
                                        inspectPeers(list.deviceList)
                                    }
                                } catch (se: SecurityException) {
                                    finish(false, "Missing permission for requestPeers: ${se.message}")
                                }
                            }
                            WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                                manager.requestConnectionInfo(channel) { info ->
                                    handleP2pInfo(info)
                                }
                            }
                        }
                    }
                }
                receiver = br
                val filter = IntentFilter().apply {
                    addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                }
                ContextCompat.registerReceiver(
                    context.applicationContext,
                    br,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )

                fun startPeerDiscovery(attempt: Int) {
                    try {
                        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                DebugLogger.i(LogCategory.WIFI, "WifiP2pManager.discoverPeers started (attempt $attempt)")
                            }

                            override fun onFailure(reason: Int) {
                                // Android Wi-Fi Direct often returns transient ERROR (0) or BUSY (2) right after cmd=39
                                if ((reason == WifiP2pManager.ERROR || reason == WifiP2pManager.BUSY) && attempt < 3 && !finished.get()) {
                                    DebugLogger.w(
                                        LogCategory.WIFI,
                                        "Wi-Fi Direct discoverPeers transient failure (reason=$reason attempt=$attempt/3); resetting P2P state & retrying..."
                                    )
                                    kotlinx.coroutines.CoroutineScope(cont.context).launch {
                                        runCatching { manager.stopPeerDiscovery(channel, null) }
                                        if (reason == WifiP2pManager.BUSY) {
                                            runCatching { manager.cancelConnect(channel, null) }
                                            runCatching { manager.removeGroup(channel, null) }
                                        }
                                        delay(1_200L)
                                        if (!finished.get() && !connectStarted.get()) {
                                            startPeerDiscovery(attempt + 1)
                                        }
                                    }
                                } else {
                                    finish(false, "Wi-Fi Direct discoverPeers failed (reason=$reason). Ensure Wi-Fi & Location are ON.")
                                }
                            }
                        })
                    } catch (se: SecurityException) {
                        finish(false, "Missing Nearby Wi-Fi / Location permission for discoverPeers: ${se.message}")
                    }
                }

                startPeerDiscovery(attempt = 1)

                // Periodic poll + rediscovery fallback so slower P2P beacons (>6s) are still caught
                kotlinx.coroutines.CoroutineScope(cont.context).launch {
                    var elapsedMs = 0L
                    while (!finished.get() && elapsedMs < 24_000L) {
                        delay(2_500L)
                        elapsedMs += 2_500L
                        if (finished.get()) break
                        if (connectStarted.get()) {
                            runCatching {
                                manager.requestConnectionInfo(channel) { info -> handleP2pInfo(info) }
                            }
                        } else {
                            runCatching {
                                manager.requestPeers(channel) { list -> inspectPeers(list.deviceList) }
                            }
                            if (elapsedMs % 5_000L == 0L && !connectStarted.get() && !finished.get()) {
                                DebugLogger.i(LogCategory.WIFI, "Retrying Wi-Fi P2P discoverPeers (${elapsedMs / 1000}s)...")
                                runCatching { manager.discoverPeers(channel, null) }
                            }
                        }
                    }
                }

                cont.invokeOnCancellation {
                    receiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
                    receiver = null
                    runCatching { manager.stopPeerDiscovery(channel, null) }
                    if (connectStarted.get() && !finished.get()) {
                        runCatching { manager.cancelConnect(channel, null) }
                    }
                }
            }
        }

        if (connected == null) {
            runCatching { manager.stopPeerDiscovery(channel, null) }
            runCatching { manager.cancelConnect(channel, null) }
            setSyncError("Timed out (25s) finding/pairing Wi-Fi Direct peer '$label'. Keep glasses awake near phone.")
            return false
        }
        return connected
    }

    private suspend fun queryConnectionInfo(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel
    ): WifiP2pInfo? = withTimeoutOrNull(1_500L) {
        suspendCancellableCoroutine { cont ->
            manager.requestConnectionInfo(channel) { info ->
                if (cont.isActive) cont.resume(info)
            }
        }
    }

    private suspend fun isTcpReachable(ip: String, port: Int, localBind: Inet4Address?): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                Socket().use { sock ->
                    if (localBind != null) {
                        sock.bind(InetSocketAddress(localBind, 0))
                    }
                    sock.connect(InetSocketAddress(ip, port), 1_000)
                }
                true
            }.getOrDefault(false)
        }

    private suspend fun removeGroupAndWait(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel
    ) {
        withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine<Unit> { cont ->
                manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        DebugLogger.i(LogCategory.WIFI, "Removed stale Wi-Fi P2P group")
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onFailure(reason: Int) {
                        DebugLogger.w(LogCategory.WIFI, "removeGroup finished reason=$reason")
                        if (cont.isActive) cont.resume(Unit)
                    }
                })
            }
        }
        delay(500)
    }

    private fun findLocalP2pAddress(): Inet4Address? {
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (nif in ifaces) {
                if (!nif.isUp) continue
                val addrs = nif.inetAddresses.toList().filterIsInstance<Inet4Address>()
                val p2pIp = addrs.firstOrNull { it.hostAddress?.startsWith("192.168.49.") == true }
                if (p2pIp != null || nif.name.contains("p2p", ignoreCase = true)) {
                    if (p2pIp != null) return p2pIp
                }
            }
            null
        }.getOrNull()
    }

    private fun bindBestP2pNetworkIfPresent(force: Boolean = false) {
        val networks = connectivityManager.allNetworks
        var p2pNet: Network? = null
        for (net in networks) {
            val lp = connectivityManager.getLinkProperties(net) ?: continue
            val iface = lp.interfaceName.orEmpty()
            val addrs = lp.linkAddresses.map { it.address.hostAddress.orEmpty() }
            if (iface.contains("p2p", ignoreCase = true) || addrs.any { it.startsWith("192.168.49.") }) {
                DebugLogger.i(LogCategory.WIFI, "Found P2P ConnectivityManager network iface=$iface addrs=$addrs")
                p2pNet = net
                break
            }
        }
        val localP2pAddr = findLocalP2pAddress()
        val localIp = localP2pAddr?.hostAddress
        if (!force && p2pNet == boundNetwork && localIp == lastBoundP2pIp && (p2pNet != null || localIp != null)) {
            return
        }
        if (p2pNet == null && localP2pAddr != null) {
            DebugLogger.i(LogCategory.WIFI, "Binding HTTP sockets to local P2P IP $localIp")
        }
        DebugLogger.i(
            LogCategory.WIFI,
            "HTTP P2P binding: network=${p2pNet ?: "none"} localIp=${localIp ?: "none"} " +
                "(previous network=$boundNetwork localIp=$lastBoundP2pIp force=$force)"
        )
        runCatching { client.connectionPool.evictAll() }
        boundNetwork = p2pNet
        lastBoundP2pIp = localIp
        client = buildClient(p2pNet, localP2pAddr)
    }

    private fun logP2pInterfaces() {
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val p2pIfaces = ifaces.filter { nif ->
                nif.isUp && (
                    nif.name.contains("p2p", ignoreCase = true) ||
                        nif.inetAddresses.toList().any { (it as? Inet4Address)?.hostAddress?.startsWith("192.168.49.") == true }
                    )
            }
            for (nif in p2pIfaces) {
                val ips = nif.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
                DebugLogger.i(LogCategory.WIFI, "NetIf ${nif.name}: ipv4=$ips")
            }
        }
    }

    private fun candidateHosts(): List<String> {
        val hosts = linkedSetOf<String>()
        p2pGroupOwnerIp?.takeIf { it.isNotBlank() }?.let { hosts.add("http://$it") }
        hosts.add("http://192.168.49.207")
        discoverP2pArpIps().forEach { hosts.add("http://$it") }
        hosts.addAll(FALLBACK_HOSTS)
        return hosts.toList()
    }

    private fun discoverP2pArpIps(): List<String> {
        val result = mutableListOf<String>()
        runCatching {
            val file = File("/proc/net/arp")
            if (!file.canRead()) return@runCatching
            file.forEachLine { line ->
                val ip = line.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                if (ip.startsWith("192.168.49.") && ip != "192.168.49.1") {
                    result.add(ip)
                }
            }
        }
        return result
    }

    suspend fun connectToGlassesWifi(ssid: String, password: String): Boolean {
        if (ssid.isBlank()) {
            setSyncError("Glasses Wi-Fi SSID is empty. Enable Wi-Fi AP on glasses or enter SSID manually.")
            return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            DebugLogger.w(LogCategory.WIFI, "Android < 10: connect manually to SSID '$ssid' in system Wi-Fi settings")
            _syncState.value = WifiSyncState.Connected
            return true
        }
        DebugLogger.i(LogCategory.WIFI, "Requesting WifiNetworkSpecifier ssid='$ssid' hasPwd=${password.isNotBlank()}")
        _syncState.value = WifiSyncState.Connecting(ssid)
        disconnectWifi()

        val result = withTimeoutOrNull(25_000L) {
            suspendCancellableCoroutine { cont ->
                val specBuilder = WifiNetworkSpecifier.Builder()
                    .setSsidPattern(PatternMatcher(ssid, PatternMatcher.PATTERN_LITERAL))
                    .setIsHiddenSsid(true)
                if (password.isNotBlank()) {
                    specBuilder.setWpa2Passphrase(password)
                }
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specBuilder.build())
                    .build()

                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val lp = connectivityManager.getLinkProperties(network)
                        DebugLogger.i(
                            LogCategory.WIFI,
                            "Wi-Fi network available ($ssid): iface=${lp?.interfaceName} addrs=${lp?.linkAddresses} routes=${lp?.routes}"
                        )
                        boundNetwork = network
                        client = buildClient(network)
                        _syncState.value = WifiSyncState.Connected
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onUnavailable() {
                        val msg = "Android could not connect to glasses Wi-Fi '$ssid' (onUnavailable — cancelled or wrong password)"
                        DebugLogger.e(LogCategory.WIFI, msg)
                        _syncState.value = WifiSyncState.Error(msg)
                        if (cont.isActive) cont.resume(false)
                    }

                    override fun onLost(network: Network) {
                        DebugLogger.w(LogCategory.WIFI, "Glasses Wi-Fi network lost ($ssid)")
                        if (boundNetwork == network) {
                            boundNetwork = null
                            client = buildClient(null)
                            _syncState.value = WifiSyncState.Idle
                        }
                    }
                }

                activeNetworkCallback = callback
                connectivityManager.requestNetwork(request, callback)
                cont.invokeOnCancellation { disconnectWifi() }
            }
        }
        if (result == null) {
            val msg = "Timed out (25s) joining glasses Wi-Fi '$ssid'"
            setSyncError(msg)
            disconnectWifi()
            return false
        }
        return result
    }

    fun disconnectWifi() {
        activeNetworkCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        activeNetworkCallback = null
        boundNetwork = null
        lastBoundP2pIp = null
        p2pGroupOwnerIp = null
        val manager = wifiP2pManager
        val channel = p2pChannel
        if (manager != null && channel != null) {
            runCatching { manager.stopPeerDiscovery(channel, null) }
            runCatching { manager.cancelConnect(channel, null) }
            runCatching { manager.removeGroup(channel, null) }
        }
        client = buildClient(null)
        _syncState.value = WifiSyncState.Idle
        DebugLogger.i(LogCategory.WIFI, "Disconnected glasses Wi-Fi Direct / network")
    }

    @Volatile
    var lastHttpCloseUnsupported: Boolean = true
        private set

    suspend fun disconnectWifiAndWait() {
        val hadActiveWifi = p2pGroupOwnerIp != null ||
            boundNetwork != null ||
            _syncState.value is WifiSyncState.Connected ||
            _syncState.value is WifiSyncState.Syncing
        // FW 1.4.8 rejects Novatek HTTP cmd=3036 (<Status>-256</Status>); tear down Wi-Fi Direct directly
        // and let BLE cmd=39 + GATT refresh cleanly re-arm the glasses camera and physical shutter button.
        lastHttpCloseUnsupported = true
        if (hadActiveWifi) {
            DebugLogger.i(LogCategory.WIFI, "Closing active glasses Wi-Fi Direct session (no HTTP cmd=3036)")
        }
        // Cancel lingering HTTP calls and evict keep-alive sockets so the glasses server releases cleanly
        runCatching { client.dispatcher.cancelAll() }
        runCatching { client.connectionPool.evictAll() }
        activeNetworkCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        activeNetworkCallback = null
        boundNetwork = null
        lastBoundP2pIp = null
        p2pGroupOwnerIp = null
        val manager = wifiP2pManager
        val channel = p2pChannel
        if (manager != null && channel != null) {
            runCatching { manager.stopPeerDiscovery(channel, null) }
            runCatching { manager.cancelConnect(channel, null) }
            removeGroupAndWait(manager, channel)
        }
        client = buildClient(null)
        _syncState.value = WifiSyncState.Idle
        DebugLogger.i(LogCategory.WIFI, "Exited glasses Wi-Fi Direct cleanly")
    }

    suspend fun fetchRemoteMediaList(): Result<List<GlassesMediaItem>> = withContext(Dispatchers.IO) {
        // Fresh P2P groups get new Network IDs / local IPs; always re-verify the HTTP binding here
        // so the first request after connect never leaks out via the home Wi-Fi interface.
        bindBestP2pNetworkIfPresent(force = true)
        _syncState.value = WifiSyncState.Syncing("Scanning glasses HTTP media server...")
        val hosts = candidateHosts()
        DebugLogger.i(LogCategory.WIFI, "Fetching remote media list (hosts=$hosts, boundNetwork=${boundNetwork != null})")

        val found = linkedMapOf<String, GlassesMediaItem>()
        val errors = mutableListOf<String>()
        var reachableBaseUrl: String? = null

        // Use a shorter connect timeout when scanning multiple fallback IPs so unreachable hosts fail fast
        val probeClient = client.newBuilder()
            .connectTimeout(2_000, TimeUnit.MILLISECONDS)
            .build()
        for (host in hosts) {
            val xmlUrl = "$host/?custom=1&cmd=3015"
            val probe = runCatching { executeGet(xmlUrl, customClient = probeClient) }
            probe.onSuccess { body ->
                reachableBaseUrl = host
                DebugLogger.i(LogCategory.WIFI, "HTTP 200 from $xmlUrl (len=${body.length}): ${body.take(220).replace("\n", " ")}")
                val regex = Regex("""<Name>([^<]+)</Name>.*?<FPATH>([^<]+)</FPATH>""", RegexOption.DOT_MATCHES_ALL)
                for (match in regex.findAll(body)) {
                    val name = match.groupValues[1].trim()
                    val fpath = match.groupValues[2].trim().replace("A:\\", "").replace("\\", "/")
                    val url = "$host/$fpath"
                    val lower = name.lowercase()
                    found[url] = GlassesMediaItem(
                        name = name,
                        remoteUrl = url,
                        isVideo = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".avi"),
                        isAudio = lower.endsWith(".wav") || lower.endsWith(".mp3") || lower.endsWith(".opus")
                    )
                }
            }.onFailure { err ->
                val detail = "$xmlUrl -> ${err.javaClass.simpleName}: ${err.message}"
                errors.add(detail)
                DebugLogger.w(LogCategory.WIFI, "Probe failed: $detail")
            }
            if (reachableBaseUrl != null) break
        }

        if (reachableBaseUrl == null && p2pGroupOwnerIp == null && boundNetwork == null) {
            val errSummary = "Cannot reach glasses HTTP server (${errors.firstOrNull() ?: "Wi-Fi Direct not connected"})"
            DebugLogger.e(LogCategory.WIFI, errSummary)
            _syncState.value = WifiSyncState.Error(errSummary)
            return@withContext Result.failure(IllegalStateException(errSummary))
        }

        val targetHost = reachableBaseUrl ?: candidateHosts().first()
        lastConnectedHost = targetHost
        if (found.isEmpty()) {
            for (dir in MEDIA_DIRS) {
                val dirUrl = "$targetHost/$dir"
                runCatching {
                    val html = executeGet(dirUrl)
                    if (reachableBaseUrl == null) reachableBaseUrl = targetHost
                    DebugLogger.i(LogCategory.WIFI, "HTTP 200 from $dirUrl (len=${html.length}): ${html.take(180).replace("\n", " ")}")
                    val hrefRegex = Regex("""href=["']([^"']+\.(?:jpg|jpeg|png|mp4|mov|avi|wav|mp3|opus))["']""", RegexOption.IGNORE_CASE)
                    for (match in hrefRegex.findAll(html)) {
                        val rawRef = match.groupValues[1]
                        val fileName = rawRef.substringAfterLast('/')
                        val url = when {
                            rawRef.startsWith("http", ignoreCase = true) -> rawRef
                            rawRef.startsWith("/") -> "$targetHost$rawRef"
                            else -> "$targetHost/$dir$rawRef"
                        }
                        val lower = fileName.lowercase()
                        found[url] = GlassesMediaItem(
                            name = fileName,
                            remoteUrl = url,
                            isVideo = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".avi"),
                            isAudio = lower.endsWith(".wav") || lower.endsWith(".mp3") || lower.endsWith(".opus")
                        )
                    }
                }.onFailure { err ->
                    val detail = "$dirUrl -> ${err.javaClass.simpleName}: ${err.message}"
                    errors.add(detail)
                    DebugLogger.w(LogCategory.WIFI, "Dir scan failed: $detail")
                }
            }
        }

        if (reachableBaseUrl == null && found.isEmpty()) {
            val errSummary = "Cannot reach glasses HTTP server (${errors.firstOrNull() ?: "network unreachable"})"
            DebugLogger.e(LogCategory.WIFI, errSummary)
            _syncState.value = WifiSyncState.Error(errSummary)
            return@withContext Result.failure(IllegalStateException(errSummary))
        }

        val list = found.values.sortedByDescending { it.name }
        DebugLogger.i(LogCategory.WIFI, "Remote media scan complete: ${list.size} file(s) found on $reachableBaseUrl")
        _remoteMedia.value = list
        _syncState.value = WifiSyncState.Connected
        Result.success(list)
    }

    suspend fun downloadItem(item: GlassesMediaItem): Result<File> = withContext(Dispatchers.IO) {
        // Re-verify the P2P binding against the LIVE interface list before every download:
        // a recreated P2P group gets a new Network ID / local IP, and reusing the stale
        // binding silently routes HTTP via the home Wi-Fi interface (6s timeout, never reaches glasses).
        bindBestP2pNetworkIfPresent(force = true)
        val safeName = sanitizeMediaFilename(item.name)
        _syncState.value = WifiSyncState.Syncing("Downloading $safeName...")
        DebugLogger.i(LogCategory.WIFI, "Downloading ${item.remoteUrl}")
        runCatching {
            val dest = resolveSafeMediaDest(safeName)
            val partFile = resolveSafeMediaDest("$safeName.part")
            val maxBytes = if (item.isVideo) 500L * 1024 * 1024 else 25L * 1024 * 1024
            var moved = false
            try {
                val req = Request.Builder().url(item.remoteUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} downloading $safeName")
                    val body = resp.body ?: error("Empty response body")
                    val contentLength = body.contentLength()
                    if (contentLength > maxBytes) {
                        error("Remote file $safeName exceeds max allowed size (${contentLength / (1024 * 1024)} MB)")
                    }
                    if (contentLength > 0L && contentLength > mediaDir.usableSpace) {
                        error("Insufficient storage for $safeName")
                    }
                    partFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                total += read
                                if (total > maxBytes) {
                                    error("Streamed download $safeName exceeded max size limit")
                                }
                                out.write(buf, 0, read)
                            }
                        }
                    }
                }
                if (dest.exists() && !dest.delete()) {
                    error("Could not overwrite existing ${dest.name}")
                }
                if (!partFile.renameTo(dest)) {
                    error("Failed to finalize ${dest.name}")
                }
                moved = true
            } finally {
                if (!moved && partFile.exists()) {
                    partFile.delete()
                }
            }
            DebugLogger.i(LogCategory.WIFI, "Downloaded $safeName (${dest.length()} bytes) -> ${dest.absolutePath}")
            refreshLocalMedia()
            _syncState.value = WifiSyncState.Connected
            dest
        }.onFailure { err ->
            val msg = "Download failed ($safeName): ${err.javaClass.simpleName}: ${err.message}"
            DebugLogger.e(LogCategory.WIFI, msg, err)
            _syncState.value = WifiSyncState.Error(msg)
        }
    }

    suspend fun triggerWifiTakePhoto(): Result<String> = withContext(Dispatchers.IO) {
        runCatching { executeGet("$lastConnectedHost/?custom=1&cmd=2017") }
    }

    suspend fun deleteRemoteFile(item: GlassesMediaItem): Result<String> = withContext(Dispatchers.IO) {
        val folder = when {
            item.remoteUrl.contains("DCIM/100HUNTI", ignoreCase = true) -> "A%3A%5CDCIM%5C100HUNTI%5C"
            item.remoteUrl.contains("Novatek/Photo", ignoreCase = true) -> "A%3A%5CNovatek%5CPhoto%5C"
            item.remoteUrl.contains("Novatek/Movie", ignoreCase = true) -> "A%3A%5CNovatek%5CMovie%5C"
            item.isVideo -> "A%3A%5CCARDV%5CMovie%5C"
            else -> "A%3A%5CCARDV%5CPhoto%5C"
        }
        runCatching {
            executeGet("$lastConnectedHost/?custom=1&cmd=4003&str=$folder${item.name}")
        }.onSuccess {
            DebugLogger.i(LogCategory.WIFI, "Deleted remote file ${item.name}")
            _remoteMedia.value = _remoteMedia.value.filterNot { it.remoteUrl == item.remoteUrl }
        }.onFailure { err ->
            DebugLogger.e(LogCategory.WIFI, "Delete failed (${item.name})", err)
        }
    }

    fun saveBlePhotoLocally(jpegBytes: ByteArray, fileName: String = "ble_${System.currentTimeMillis()}.jpg"): File {
        val dest = resolveSafeMediaDest(sanitizeMediaFilename(fileName))
        dest.writeBytes(jpegBytes)
        DebugLogger.i(LogCategory.WIFI, "Saved BLE JPEG locally: ${dest.name} (${jpegBytes.size} bytes)")
        refreshLocalMedia()
        return dest
    }

    fun refreshLocalMedia() {
        val files = mediaDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val lower = file.name.lowercase()
                GlassesMediaItem(
                    name = file.name,
                    remoteUrl = file.toURI().toString(),
                    isVideo = lower.endsWith(".mp4") || lower.endsWith(".mov"),
                    isAudio = lower.endsWith(".wav") || lower.endsWith(".mp3") || lower.endsWith(".opus"),
                    localFile = file
                )
            }
            .orEmpty()
        _localMedia.value = files
    }

    private fun sanitizeMediaFilename(rawName: String): String {
        val cleaned = rawName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .trim('.')
        require(cleaned.isNotBlank() && cleaned != "." && cleaned != "..") {
            "Invalid media filename: $rawName"
        }
        return cleaned
    }

    private fun resolveSafeMediaDest(safeName: String): File {
        val mediaRoot = mediaDir.canonicalFile
        val candidate = File(mediaRoot, safeName).canonicalFile
        require(candidate.parentFile == mediaRoot) {
            "Rejected out-of-bounds media path: $safeName"
        }
        return candidate
    }

    private fun executeGet(url: String, customClient: OkHttpClient = client): String {
        val req = Request.Builder().url(url).build()
        customClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} for $url")
            return resp.body?.string().orEmpty()
        }
    }
}
