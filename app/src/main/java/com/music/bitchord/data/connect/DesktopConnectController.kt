package com.music.bitchord.data.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.music.bitchord.data.DebugLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.websocket.CloseReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Bridge implemented by PlaybackService so DesktopConnectController can hand off playback cleanly. */
interface CrossControlServiceBridge {
    val isLocallyPlayingOrStarting: Boolean
    fun localQueueSnapshot(): LocalQueueSnapshot?
    suspend fun pauseLocalAndConfirm(timeoutMs: Long = 1_500L): Boolean
    fun resumeOnPhoneFromRemote(
        tracks: List<ConnectTrack>,
        currentTrack: ConnectTrack?,
        positionMs: Long,
        play: Boolean,
        repeatMode: String,
    )
    fun findDurationInLocalQueue(videoId: String): Long
}

data class LocalQueueSnapshot(
    val tracks: List<ConnectTrack>,
    val index: Int,
    val positionMs: Long,
    val playing: Boolean,
    val repeatMode: String,
    val hasOnlyLocalUnplayableTrack: Boolean = false,
)

/**
 * Android-side client for discovering, pairing with, and controlling Nova Desktop over LAN Connect.
 */
object DesktopConnectController {
    private const val TAG = "DesktopConnectCtrl"
    private const val PING_INTERVAL_MS = 6_000L
    private const val PONG_TIMEOUT_NS = 18_000_000_000L
    private const val RETURN_OUTPUT_FALLBACK_MS = 2_500L
    private const val MAX_RECONNECT_ATTEMPTS = 5
    private val RECONNECT_BACKOFF_MS = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)

    data class State(
        val devices: List<PcConnectDevice> = emptyList(),
        val connectedDeviceId: String? = null,
        val connectedName: String? = null,
        val connectingDeviceId: String? = null,
        val connectionState: CrossControlConnectionState = CrossControlConnectionState.DISCONNECTED,
        val targetDeviceId: String? = null,
        val failureReason: ConnectFailureReason = ConnectFailureReason.NONE,
        val reconnectAttempt: Int = 0,
        val discovering: Boolean = false,
        val pairing: Boolean = false,
        val error: String? = null,
    ) {
        val connected: Boolean get() = connectionState == CrossControlConnectionState.CONNECTED && connectedDeviceId != null
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient by lazy {
        HttpClient(OkHttp) {
            expectSuccess = false
            install(WebSockets)
            engine {
                config {
                    connectTimeout(5, TimeUnit.SECONDS)
                    readTimeout(0, TimeUnit.SECONDS)
                    writeTimeout(10, TimeUnit.SECONDS)
                    pingInterval(15, TimeUnit.SECONDS)
                }
            }
        }
    }

    private val lock = Any()
    private val savedPcs = LinkedHashMap<String, SavedPcDevice>()
    private val discoveredPeers = LinkedHashMap<String, ConnectDiscoveredPeer>()
    private val nsdResolveMutex = Mutex()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _remote = MutableStateFlow(PcRemotePlaybackState())
    val remote: StateFlow<PcRemotePlaybackState> = _remote.asStateFlow()

    private val _autoReconnect = MutableStateFlow(true)
    val autoReconnect: StateFlow<Boolean> = _autoReconnect.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var bridgeRef: CrossControlServiceBridge? = null
    @Volatile private var routeGeneration = 0L
    @Volatile private var pauseReceipt: Pair<Long, CompletableDeferred<Unit>>? = null
    @Volatile private var canReturnOutput = false
    @Volatile private var session: ConnectSecureChannel.SecureSession? = null
    private var connectionJob: Job? = null
    private var reconnectJob: Job? = null
    private var returnOutputFallbackJob: Job? = null
    private var durationSyncJob: Job? = null
    private var probeJob: Job? = null
    private var ephemeralUdpProbeJob: Job? = null
    @Volatile private var activeDevice: SavedPcDevice? = null
    @Volatile private var lastSeq: Long = -1L
    @Volatile private var currentSessionId: String? = null
    @Volatile private var currentSessionEpoch: Long = 0L
    @Volatile private var lastServerActivityNanos: Long = 0L
    @Volatile private var manualDisconnect: Boolean = false

    private var discoveryRefCount = 0
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var initialized = false

    private val reachablePeers = mutableSetOf<String>()
    private val probing = AtomicBoolean(false)

    @Synchronized
    fun init(context: Context) {
        AndroidConnectHost.init(context)
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        _autoReconnect.value = AndroidConnectStore.autoReconnect
        loadSavedPcs()
        publishDevices()
    }

    fun attachBridge(context: Context, bridge: CrossControlServiceBridge) {
        init(context)
        bridgeRef = bridge
        onForeground()
        probeJob?.cancel()
        probeJob = scope.launch {
            while (isActive) {
                if (!_state.value.connected) probeSavedPcs()
                delay(4_000L)
            }
        }
    }

    fun detachBridge(bridge: CrossControlServiceBridge) {
        if (bridgeRef !== bridge) return
        probeJob?.cancel()
        probeJob = null
        bridgeRef = null
    }

    fun onForeground() {
        if (bridgeRef == null) return
        if (_state.value.connected) {
            sendControl(ConnectClientFrame.sync())
            return
        }
        probeSavedPcs()
        restoreOutput()
    }

    private fun rememberOutput(id: String?) {
        AndroidConnectStore.lastRemoteOutput = id.orEmpty()
    }

    private fun restoreOutput(reachableId: String? = null) {
        val bridge = bridgeRef ?: return
        val id = AndroidConnectStore.lastRemoteOutput.takeIf { it.isNotEmpty() } ?: return
        if (reachableId != null && id != reachableId) return
        val restore = canRestoreRemoteOutput(
            savedOutputId = id,
            autoReconnect = _autoReconnect.value && !manualDisconnect,
            connectionState = _state.value.connectionState,
            locallyBusy = bridge.isLocallyPlayingOrStarting,
            hasIncomingController = AndroidConnectHost.hasActiveSessions(),
        )
        if (!restore) return
        connect(id, isReconnect = true)
    }

    fun setAutoReconnect(enabled: Boolean) {
        _autoReconnect.value = enabled
        AndroidConnectStore.autoReconnect = enabled
        if (!enabled) {
            reconnectJob?.cancel()
            reconnectJob = null
            if (_state.value.connectionState == CrossControlConnectionState.RECONNECTING) {
                _state.update {
                    it.copy(
                        connectingDeviceId = null,
                        connectionState = CrossControlConnectionState.DISCONNECTED,
                        reconnectAttempt = 0,
                    )
                }
                publishDevices()
            }
        }
    }

    fun onPeerDiscovered(peer: ConnectDiscoveredPeer) {
        if (!peer.platform.equals("pc", ignoreCase = true)) return
        synchronized(lock) {
            discoveredPeers[peer.deviceId] = peer
        }
        publishDevices()
    }

    fun onPeerLost(deviceId: String) {
        synchronized(lock) {
            discoveredPeers.remove(deviceId)
        }
        publishDevices()
    }

    /**
     * Starts on-demand discovery (NsdManager + MulticastLock + UDP probe + saved PC probe)
     * while the Cross Control screen or Audio Output sheet is visible.
     */
    fun discover(): () -> Unit {
        synchronized(lock) {
            discoveryRefCount++
            if (discoveryRefCount == 1) {
                startPeerDiscovery()
                _state.update { it.copy(discovering = true) }
            }
        }
        probeSavedPcs()
        publishDevices()
        return {
            synchronized(lock) {
                discoveryRefCount = (discoveryRefCount - 1).coerceAtLeast(0)
                if (discoveryRefCount == 0) {
                    stopPeerDiscovery()
                    _state.update { it.copy(discovering = false) }
                }
            }
        }
    }

    private fun startPeerDiscovery() {
        val ctx = appContext ?: return
        runCatching {
            val wifi = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wifi != null && multicastLock == null) {
                multicastLock = wifi.createMulticastLock("NovaCrossControl").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
        val nsd = runCatching { ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull()
        if (nsd != null && nsdDiscoveryListener == null) {
            val localId = AndroidConnectHost.state.value.deviceId
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    DebugLog.w(TAG, "NSD startDiscovery failed: $errorCode")
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    scope.launch {
                        resolveServiceSerialized(nsd, serviceInfo, localId)
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    val attrs = serviceInfo.attributes
                    val id = attrs["id"]?.decodeToString()?.trim()
                    if (!id.isNullOrEmpty() && id != localId) {
                        onPeerLost(id)
                    }
                }
            }
            nsdDiscoveryListener = listener
            runCatching {
                nsd.discoverServices("${ConnectProtocol.MDNS_SERVICE_TYPE}.", NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure {
                DebugLog.w(TAG, "NSD discoverServices failed", it)
                nsdDiscoveryListener = null
            }
        }
        if (AndroidConnectHost.state.value.running) {
            AndroidConnectHost.sendUdpProbe()
        } else {
            triggerEphemeralUdpProbe()
        }
    }

    private fun stopPeerDiscovery() {
        val ctx = appContext
        val nsd = ctx?.let { runCatching { it.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull() }
        val listener = nsdDiscoveryListener
        nsdDiscoveryListener = null
        if (nsd != null && listener != null) {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        ephemeralUdpProbeJob?.cancel()
        ephemeralUdpProbeJob = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveServiceSerialized(
        nsd: NsdManager,
        serviceInfo: NsdServiceInfo,
        localId: String,
    ) = nsdResolveMutex.withLock {
        val resolved = withTimeoutOrNull(3_000L) {
            val deferred = CompletableDeferred<NsdServiceInfo?>()
            nsd.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        deferred.complete(null)
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        deferred.complete(info)
                    }
                },
            )
            deferred.await()
        } ?: return@withLock

        val attrs = resolved.attributes
        val id = attrs["id"]?.decodeToString()?.trim().orEmpty()
        val platform = attrs["platform"]?.decodeToString()?.trim().orEmpty()
        if (id.isEmpty() || id == localId) return@withLock
        if (platform.isNotEmpty() && !platform.equals("pc", ignoreCase = true)) return@withLock
        val host = resolved.host?.hostAddress?.takeIf { it.isNotBlank() && !it.startsWith("127.") } ?: return@withLock
        val port = resolved.port.takeIf { it in 1..65535 } ?: return@withLock
        val name = attrs["name"]?.decodeToString()?.trim()?.takeIf { it.isNotEmpty() } ?: resolved.serviceName
        val fp = ConnectPairLink.normalizeFingerprint(attrs["fp"]?.decodeToString()).orEmpty()
        val version = attrs["v"]?.decodeToString()?.toIntOrNull() ?: 1
        onPeerDiscovered(
            ConnectDiscoveredPeer(
                deviceId = id,
                deviceName = name,
                platform = platform.ifBlank { "pc" },
                host = host,
                port = port,
                identityFingerprint = fp,
                protocolVersion = version,
            ),
        )
    }

    private fun triggerEphemeralUdpProbe() {
        ephemeralUdpProbeJob?.cancel()
        ephemeralUdpProbeJob = scope.launch {
            val hostSnap = AndroidConnectHost.state.value
            val probe = ConnectDiscoveryPacket(
                kind = ConnectProtocol.DISCOVERY_PROBE,
                deviceId = hostSnap.deviceId,
                deviceName = hostSnap.deviceName,
                platform = "android",
                port = hostSnap.port,
                identityFingerprint = hostSnap.identityFingerprint,
            )
            val bytes = json.encodeToString(probe).toByteArray(StandardCharsets.UTF_8)
            runCatching {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 1_500
                    for (addr in discoverBroadcastAddresses()) {
                        runCatching {
                            socket.send(DatagramPacket(bytes, bytes.size, addr, ConnectProtocol.DISCOVERY_PORT))
                        }
                    }
                    val buf = ByteArray(2048)
                    val deadline = System.currentTimeMillis() + 1_600L
                    while (isActive && System.currentTimeMillis() < deadline) {
                        val packet = DatagramPacket(buf, buf.size)
                        val ok = runCatching { socket.receive(packet) }.isSuccess
                        if (!ok) break
                        val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                        val msg = runCatching { json.decodeFromString<ConnectDiscoveryPacket>(text) }.getOrNull()
                            ?: continue
                        if (!msg.platform.equals("pc", ignoreCase = true) || msg.port !in 1..65535) continue
                        val senderIp = packet.address?.hostAddress ?: continue
                        val msgFp = ConnectPairLink.normalizeFingerprint(msg.identityFingerprint).orEmpty()
                        onPeerDiscovered(
                            ConnectDiscoveredPeer(
                                deviceId = msg.deviceId,
                                deviceName = msg.deviceName.ifBlank { senderIp },
                                platform = msg.platform,
                                host = senderIp,
                                port = msg.port,
                                identityFingerprint = msgFp,
                                protocolVersion = msg.protocolVersion,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun pairWithPrompt(
        host: String,
        port: Int,
        nameHint: String? = null,
        expectedFingerprint: String? = null,
    ) {
        pairInternal(
            host = host,
            port = port,
            pin = "",
            mode = ConnectProtocol.PAIR_MODE_PROMPT,
            nameHint = nameHint,
            expectedFingerprint = expectedFingerprint,
        )
    }

    fun pairWithPin(
        host: String,
        port: Int,
        pin: String,
        nameHint: String? = null,
        expectedFingerprint: String? = null,
    ) {
        pairInternal(
            host = host,
            port = port,
            pin = pin.filter(Char::isDigit),
            mode = ConnectProtocol.PAIR_MODE_PIN,
            nameHint = nameHint,
            expectedFingerprint = expectedFingerprint,
        )
    }

    fun pairWithLink(rawInput: String, fallbackPin: String = "") {
        val parsed = ConnectPairLink.parse(rawInput)
        if (parsed == null) {
            _state.update { it.copy(error = "Enter a valid pairing link or IP:port address.") }
            return
        }
        val pin = parsed.pin?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }
            ?: fallbackPin.filter(Char::isDigit).takeIf { it.isNotEmpty() }
        if (pin != null) {
            pairWithPin(
                host = parsed.host,
                port = parsed.port,
                pin = pin,
                nameHint = parsed.deviceName,
                expectedFingerprint = parsed.fingerprint,
            )
        } else {
            pairWithPrompt(
                host = parsed.host,
                port = parsed.port,
                nameHint = parsed.deviceName,
                expectedFingerprint = parsed.fingerprint,
            )
        }
    }

    private fun pairInternal(
        host: String,
        port: Int,
        pin: String,
        mode: String,
        nameHint: String?,
        expectedFingerprint: String? = null,
    ) {
        val cleanHost = host.trim()
        if (!ConnectPairLink.isValidHost(cleanHost) || port !in 1..65535) {
            _state.update { it.copy(error = "Invalid PC host or port.") }
            return
        }
        if (mode == ConnectProtocol.PAIR_MODE_PIN && !ConnectCrypto.isValidPin(pin)) {
            _state.update { it.copy(error = "PIN must be ${ConnectProtocol.MIN_PIN_LENGTH} to ${ConnectProtocol.MAX_PIN_LENGTH} digits.") }
            return
        }
        _state.update { it.copy(pairing = true, error = null) }
        scope.launch {
            val hostSnap = AndroidConnectHost.awaitRunningSnapshot()
            val clientIdentity = AndroidConnectHost.identity
            val result = runCatching {
                var pairedDevice: SavedPcDevice? = null
                httpClient.webSocket(urlString = "ws://$cleanHost:$port${ConnectProtocol.WS_V2_PATH}") {
                    val hs = ConnectSecureChannel.performClientHandshake(
                        session = this,
                        clientId = hostSnap.deviceId,
                        clientIdentity = clientIdentity,
                        expectedHostFingerprint = expectedFingerprint,
                        authTimeoutMs = if (mode == ConnectProtocol.PAIR_MODE_PROMPT) 65_000L else 15_000L,
                    ) { transcriptHash ->
                        ConnectV2AuthRequest(
                            kind = ConnectProtocol.AUTH_KIND_PAIR,
                            clientSignature = ConnectCrypto.signTranscript(
                                clientIdentity.privateKey,
                                transcriptHash,
                                ConnectSecureChannel.LABEL_CLIENT_AUTH,
                            ),
                            mode = mode,
                            pin = pin,
                            clientName = hostSnap.deviceName.ifBlank { "Nova Android" },
                            platform = "android",
                            receiverId = hostSnap.deviceId.takeIf { hostSnap.running && it.isNotBlank() },
                            receiverPort = hostSnap.port.takeIf { hostSnap.running && it in 1..65535 },
                        )
                    }
                    if (!hs.authResponse.ok || hs.authResponse.token.isNullOrBlank()) {
                        val msg = hs.authResponse.message?.takeIf { it.isNotBlank() }
                            ?: hs.authResponse.error
                            ?: "Pairing rejected"
                        throw IllegalStateException(msg)
                    }
                    pairedDevice = SavedPcDevice(
                        deviceId = hs.authResponse.deviceId ?: hs.hostHello.deviceId,
                        name = hs.authResponse.deviceName?.ifBlank { null }
                            ?: hs.hostHello.deviceName.ifBlank { nameHint ?: cleanHost },
                        host = cleanHost,
                        port = port,
                        token = hs.authResponse.token!!,
                        lastConnectedMs = System.currentTimeMillis(),
                        identityFingerprint = hs.hostFingerprint,
                        protocolVersion = ConnectProtocol.VERSION,
                    )
                    hs.session.close(CloseReason(CloseReason.Codes.NORMAL, "paired"))
                }
                pairedDevice ?: throw IllegalStateException("Pairing did not complete")
            }
            result.onSuccess { saved ->
                synchronized(lock) {
                    savedPcs[saved.deviceId] = saved
                    persistSavedPcsLocked()
                }
                _state.update { it.copy(pairing = false, error = null) }
                publishDevices()
                connect(saved.deviceId)
            }.onFailure { err ->
                val message = when (err) {
                    is ProtocolIncompatibleException -> ConnectFailureReason.PROTOCOL_INCOMPATIBLE.userMessage(nameHint)
                    is HostIdentityMismatchException -> ConnectFailureReason.IDENTITY_MISMATCH.userMessage(nameHint)
                    else -> err.message ?: "Pairing failed"
                }
                _state.update { it.copy(pairing = false, error = message) }
            }
        }
    }

    fun connect(deviceId: String, isReconnect: Boolean = false, reconnectAttempt: Int = 0) {
        val currentState = _state.value
        if (!isReconnect && (
                (currentState.connected && currentState.connectedDeviceId == deviceId) ||
                    (currentState.connectionState.isInProgress && currentState.targetDeviceId == deviceId)
                )
        ) {
            return
        }
        val (saved, candidateHost, candidatePort, candidateName) = synchronized(lock) {
            val base = savedPcs[deviceId] ?: return
            val live = discoveredPeers[deviceId]
            val useLive = live != null &&
                (live.identityFingerprint.isBlank() || ConnectCrypto.constantTimeEquals(live.identityFingerprint, base.identityFingerprint))
            Quad(
                base,
                if (useLive) live!!.host else base.host,
                if (useLive) live!!.port else base.port,
                if (useLive) live!!.deviceName.ifBlank { base.name } else base.name,
            )
        }
        if (saved.requiresRepair) {
            _state.update {
                it.copy(
                    connectionState = CrossControlConnectionState.FAILED,
                    targetDeviceId = saved.deviceId,
                    failureReason = ConnectFailureReason.PROTOCOL_INCOMPATIBLE,
                    error = ConnectFailureReason.PROTOCOL_INCOMPATIBLE.userMessage(saved.name),
                )
            }
            publishDevices()
            return
        }
        if (!isReconnect) {
            rememberOutput(null)
            reconnectJob?.cancel()
            reconnectJob = null
        }
        manualDisconnect = false
        disconnectInternal(resumeHere = false, preserveReconnect = isReconnect, keepOutput = _remote.value.active)
        manualDisconnect = false
        activeDevice = saved
        val connectionGeneration = routeGeneration
        lastSeq = -1L
        currentSessionId = null
        currentSessionEpoch = 0L
        lastServerActivityNanos = System.nanoTime()

        _state.update {
            it.copy(
                connectingDeviceId = saved.deviceId,
                targetDeviceId = saved.deviceId,
                connectionState = if (isReconnect) CrossControlConnectionState.RECONNECTING else CrossControlConnectionState.CONNECTING,
                failureReason = ConnectFailureReason.NONE,
                reconnectAttempt = reconnectAttempt,
                error = null,
            )
        }
        publishDevices()
        CrossControlLog.record(
            if (isReconnect) CrossControlLog.CAT_RECONNECT else CrossControlLog.CAT_CONNECTION,
            "${if (isReconnect) "Reconnecting (attempt $reconnectAttempt)" else "Connecting"} to ${saved.name} ($candidateHost:$candidatePort)",
        )

        connectionJob = scope.launch {
            var disconnectError: String? = null
            var failureReason = ConnectFailureReason.NONE
            var unauthorized = false
            var wasConnected = false
            val hostSnap = AndroidConnectHost.awaitRunningSnapshot()
            val clientIdentity = AndroidConnectHost.identity
            try {
                _state.update {
                    if (connectionGeneration == routeGeneration && !isReconnect) {
                        it.copy(connectionState = CrossControlConnectionState.AUTHENTICATING)
                    } else it
                }
                publishDevices()
                httpClient.webSocket(urlString = "ws://$candidateHost:$candidatePort${ConnectProtocol.WS_V2_PATH}") {
                    val hs = ConnectSecureChannel.performClientHandshake(
                        session = this,
                        clientId = hostSnap.deviceId,
                        clientIdentity = clientIdentity,
                        expectedHostFingerprint = saved.identityFingerprint,
                        expectedHostDeviceId = saved.deviceId,
                    ) { transcriptHash ->
                        ConnectV2AuthRequest(
                            kind = ConnectProtocol.AUTH_KIND_AUTH,
                            clientSignature = ConnectCrypto.signTranscript(
                                clientIdentity.privateKey,
                                transcriptHash,
                                ConnectSecureChannel.LABEL_CLIENT_AUTH,
                            ),
                            tokenProof = ConnectCrypto.computeTokenProof(
                                saved.token,
                                transcriptHash,
                                ConnectSecureChannel.LABEL_TOKEN_PROOF,
                            ),
                            isReverse = saved.pairedClientId != null,
                            receiverId = hostSnap.deviceId.takeIf { hostSnap.running && it.isNotBlank() },
                            receiverPort = hostSnap.port.takeIf { hostSnap.running && it in 1..65535 },
                        )
                    }
                    if (!hs.authResponse.ok) {
                        unauthorized = hs.authResponse.error == "auth_failed"
                        failureReason = when (hs.authResponse.error) {
                            "protocol_incompatible" -> ConnectFailureReason.PROTOCOL_INCOMPATIBLE
                            else -> ConnectFailureReason.AUTH_FAILED
                        }
                        disconnectError = hs.authResponse.message?.takeIf { it.isNotBlank() }
                            ?: failureReason.userMessage(saved.name)
                        return@webSocket
                    }

                    val verifiedDevice = synchronized(lock) {
                        val current = savedPcs[saved.deviceId] ?: saved
                        if (current.host != candidateHost || current.port != candidatePort || current.name != candidateName) {
                            val updated = current.copy(
                                host = candidateHost,
                                port = candidatePort,
                                name = candidateName,
                                lastConnectedMs = System.currentTimeMillis(),
                            )
                            savedPcs[saved.deviceId] = updated
                            persistSavedPcsLocked()
                            updated
                        } else {
                            current
                        }
                    }
                    activeDevice = verifiedDevice
                    val secureSession = hs.session
                    session = secureSession
                    lastServerActivityNanos = System.nanoTime()
                    _state.update {
                        if (connectionGeneration == routeGeneration) {
                            it.copy(connectionState = CrossControlConnectionState.SYNCHRONIZING)
                        } else it
                    }
                    publishDevices()
                    val pingJob = launch {
                        while (isActive) {
                            delay(PING_INTERVAL_MS)
                            val elapsedNs = System.nanoTime() - lastServerActivityNanos
                            if (elapsedNs > PONG_TIMEOUT_NS) {
                                CrossControlLog.record(
                                    CrossControlLog.CAT_CONNECTION,
                                    "Heartbeat timeout (${elapsedNs / 1_000_000_000L}s) for ${verifiedDevice.name}",
                                    sessionId = currentSessionId,
                                )
                                runCatching {
                                    secureSession.close(CloseReason(CloseReason.Codes.GOING_AWAY, "heartbeat_timeout"))
                                }
                                break
                            }
                            sendFrame(
                                ConnectClientFrame.ping(System.currentTimeMillis()).copy(
                                    sessionId = currentSessionId,
                                    sessionEpoch = currentSessionEpoch.takeIf { it > 0L },
                                ),
                            )
                        }
                    }
                    try {
                        while (true) {
                            val text = secureSession.receiveEncrypted() ?: break
                            lastServerActivityNanos = System.nanoTime()
                            val serverFrame = runCatching {
                                json.decodeFromString<ConnectServerFrame>(text)
                            }.getOrNull() ?: continue
                            if (connectionGeneration != routeGeneration && serverFrame.type != ConnectProtocol.FRAME_PAUSED) continue
                            if (serverFrame.type == ConnectProtocol.FRAME_WELCOME) {
                                wasConnected = true
                            }
                            handleServerFrame(
                                device = verifiedDevice,
                                frame = serverFrame,
                                isReconnect = isReconnect,
                            )
                        }
                        val reason = closeReason.await()
                        if (reason?.message == "settings_disconnect" && connectionGeneration == routeGeneration) {
                            peerDisconnected()
                            manualDisconnect = true
                        } else if (reason?.code == CloseReason.Codes.VIOLATED_POLICY.code) {
                            if (reason.message == "protocol_incompatible") {
                                failureReason = ConnectFailureReason.PROTOCOL_INCOMPATIBLE
                                disconnectError = failureReason.userMessage(verifiedDevice.name)
                            } else {
                                unauthorized = true
                                failureReason = ConnectFailureReason.AUTH_FAILED
                                disconnectError = "Device was unpaired on PC. Pair again."
                                CrossControlLog.record(CrossControlLog.CAT_AUTH, "Session rejected (unpaired)", sessionId = currentSessionId)
                            }
                        } else if (!manualDisconnect && reason?.message == "heartbeat_timeout") {
                            failureReason = ConnectFailureReason.TIMEOUT
                            disconnectError = failureReason.userMessage(verifiedDevice.name)
                        } else if (!manualDisconnect) {
                            failureReason = ConnectFailureReason.APP_CLOSED
                            disconnectError = failureReason.userMessage(verifiedDevice.name)
                        }
                    } finally {
                        pingJob.cancel()
                        if (session === secureSession) session = null
                    }
                }
            } catch (_: CancellationException) {
                if (connectionGeneration != routeGeneration) return@launch
                failureReason = ConnectFailureReason.NETWORK_UNREACHABLE
                disconnectError = failureReason.userMessage(saved.name)
            } catch (e: HostIdentityMismatchException) {
                failureReason = ConnectFailureReason.IDENTITY_MISMATCH
                disconnectError = failureReason.userMessage(saved.name)
            } catch (e: ProtocolIncompatibleException) {
                failureReason = ConnectFailureReason.PROTOCOL_INCOMPATIBLE
                disconnectError = failureReason.userMessage(saved.name)
            } catch (e: Exception) {
                failureReason = classifyFailure(e)
                disconnectError = failureReason.userMessage(saved.name)
                CrossControlLog.record(
                    CrossControlLog.CAT_CONNECTION,
                    "Connection failed (${failureReason.name}): ${e.javaClass.simpleName}",
                    sessionId = currentSessionId,
                )
            } finally {
                if (connectionGeneration == routeGeneration) {
                    activeDevice = null
                    currentSessionId = null
                    currentSessionEpoch = 0L
                    if (manualDisconnect || unauthorized) _remote.value = PcRemotePlaybackState()
                    else if (_remote.value.active) _remote.update { it.copy(isLoading = true, isPlaying = false) }
                    if (unauthorized) {
                        synchronized(lock) {
                            savedPcs.remove(saved.deviceId)
                            persistSavedPcsLocked()
                        }
                    }
                    val shouldReconnect = !manualDisconnect && !unauthorized &&
                        failureReason != ConnectFailureReason.IDENTITY_MISMATCH &&
                        failureReason != ConnectFailureReason.PROTOCOL_INCOMPATIBLE &&
                        _autoReconnect.value &&
                        (wasConnected || isReconnect) && reconnectAttempt < MAX_RECONNECT_ATTEMPTS
                    if (shouldReconnect) {
                        val nextAttempt = reconnectAttempt + 1
                        _state.update {
                            it.copy(
                                connectedDeviceId = null,
                                connectedName = null,
                                connectingDeviceId = saved.deviceId,
                                targetDeviceId = saved.deviceId,
                                connectionState = CrossControlConnectionState.RECONNECTING,
                                failureReason = failureReason,
                                reconnectAttempt = nextAttempt,
                                error = null,
                            )
                        }
                        publishDevices()
                        scheduleReconnect(saved.deviceId, nextAttempt)
                    } else {
                        val finalState = if (!manualDisconnect && failureReason != ConnectFailureReason.NONE) {
                            CrossControlConnectionState.FAILED
                        } else {
                            CrossControlConnectionState.DISCONNECTED
                        }
                        _state.update {
                            it.copy(
                                connectedDeviceId = null,
                                connectedName = null,
                                connectingDeviceId = null,
                                targetDeviceId = if (finalState == CrossControlConnectionState.FAILED) saved.deviceId else null,
                                connectionState = finalState,
                                failureReason = if (manualDisconnect) ConnectFailureReason.NONE else failureReason,
                                reconnectAttempt = 0,
                                error = if (manualDisconnect) null else disconnectError,
                            )
                        }
                        publishDevices()
                    }
                }
            }
        }
    }

    private fun scheduleReconnect(deviceId: String, attempt: Int) {
        reconnectJob?.cancel()
        val baseDelay = RECONNECT_BACKOFF_MS[(attempt - 1).coerceIn(0, RECONNECT_BACKOFF_MS.lastIndex)]
        val jitter = (Math.random() * 600.0).toLong()
        val delayMs = baseDelay + jitter
        reconnectJob = scope.launch {
            delay(delayMs)
            if (manualDisconnect) return@launch
            connect(deviceId, isReconnect = true, reconnectAttempt = attempt)
        }
    }

    private fun classifyFailure(e: Exception): ConnectFailureReason = when (e) {
        is java.net.SocketTimeoutException -> ConnectFailureReason.TIMEOUT
        is java.net.ConnectException -> ConnectFailureReason.APP_CLOSED
        is java.net.UnknownHostException -> ConnectFailureReason.DEVICE_OFFLINE
        is java.net.NoRouteToHostException -> ConnectFailureReason.NETWORK_UNREACHABLE
        is java.net.BindException -> ConnectFailureReason.BIND_FAILED
        else -> {
            val msg = e.message?.lowercase().orEmpty()
            when {
                "timeout" in msg -> ConnectFailureReason.TIMEOUT
                "refused" in msg -> ConnectFailureReason.APP_CLOSED
                "unreachable" in msg -> ConnectFailureReason.NETWORK_UNREACHABLE
                else -> ConnectFailureReason.UNKNOWN
            }
        }
    }

    fun takeLocalOwnership() {
        if (_state.value.run { connected || connectingDeviceId != null } || _remote.value.active) {
            disconnect(resumeHere = false)
        } else {
            rememberOutput(null)
        }
    }

    fun disconnect(resumeHere: Boolean) {
        manualDisconnect = true
        rememberOutput(null)
        reconnectJob?.cancel()
        reconnectJob = null
        disconnectInternal(resumeHere, preserveReconnect = false)
    }

    fun cancelConnect() {
        manualDisconnect = true
        rememberOutput(null)
        reconnectJob?.cancel()
        reconnectJob = null
        disconnectInternal(resumeHere = false, preserveReconnect = false)
    }

    fun forgetDevice(deviceId: String) {
        if (_state.value.connectedDeviceId == deviceId ||
            _state.value.connectingDeviceId == deviceId ||
            _state.value.targetDeviceId == deviceId
        ) {
            manualDisconnect = true
            rememberOutput(null)
            reconnectJob?.cancel()
            reconnectJob = null
            disconnectInternal(resumeHere = false, preserveReconnect = false)
        }
        synchronized(lock) {
            savedPcs.remove(deviceId)
            persistSavedPcsLocked()
        }
        publishDevices()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    internal fun authenticateReverseV2(
        clientId: String,
        clientFingerprint: String,
        transcriptHash: ByteArray,
        tokenProof: String,
    ): ConnectPairedClient? = synchronized(lock) {
        if (clientId.isBlank() || clientFingerprint.isBlank() || tokenProof.isBlank()) return@synchronized null
        val localDeviceId = AndroidConnectHost.state.value.deviceId
        savedPcs.values.firstOrNull { saved ->
            saved.pairedClientId == null &&
                !saved.requiresRepair &&
                ConnectCrypto.constantTimeEquals(saved.identityFingerprint, clientFingerprint) &&
                ConnectCrypto.verifyTokenProof(
                    ConnectCrypto.deriveReverseToken(saved.token, saved.deviceId, localDeviceId),
                    transcriptHash,
                    ConnectSecureChannel.LABEL_TOKEN_PROOF,
                    tokenProof,
                )
        }?.let {
            ConnectPairedClient(
                clientId = it.deviceId,
                clientName = it.name,
                platform = "pc",
                token = it.token,
                identityFingerprint = it.identityFingerprint,
                protocolVersion = ConnectProtocol.VERSION,
            )
        }
    }

    internal fun peerDisconnected() {
        manualDisconnect = true
        rememberOutput(null)
        reconnectJob?.cancel()
    }

    internal fun returnDevice(
        clientId: String,
        advertised: String?,
        reverse: Boolean,
        peerFingerprint: String? = null,
    ): String? = synchronized(lock) {
        savedPcs.values.firstOrNull {
            if (reverse) {
                it.deviceId == clientId
            } else if (advertised != null) {
                it.deviceId == advertised && (it.pairedClientId == clientId || it.pairedClientId == null)
            } else {
                it.pairedClientId == clientId ||
                    (!peerFingerprint.isNullOrBlank() &&
                        it.identityFingerprint.isNotBlank() &&
                        ConnectCrypto.constantTimeEquals(it.identityFingerprint, peerFingerprint))
            }
        }?.deviceId
    }

    internal fun rememberReturnRoute(
        clientId: String,
        receiverId: String,
        name: String,
        host: String,
        port: Int,
        pairedToken: String,
        peerFingerprint: String,
        hostDeviceId: String,
    ) {
        if (receiverId.isBlank() || receiverId.length > 128 || port !in 1..65535 || peerFingerprint.isBlank()) return
        val derivedReverse = ConnectCrypto.deriveReverseToken(pairedToken, hostDeviceId, clientId)
        synchronized(lock) {
            val existing = savedPcs[receiverId]
            val route = if (existing != null && existing.pairedClientId == null) {
                if (existing.identityFingerprint.isNotBlank() &&
                    !ConnectCrypto.constantTimeEquals(existing.identityFingerprint, peerFingerprint)
                ) {
                    return
                }
                existing.copy(
                    name = name.ifBlank { existing.name },
                    host = host,
                    port = port,
                    identityFingerprint = peerFingerprint,
                    protocolVersion = ConnectProtocol.VERSION,
                )
            } else if (existing != null && existing.pairedClientId != clientId) {
                return
            } else {
                SavedPcDevice(
                    deviceId = receiverId,
                    name = name,
                    host = host,
                    port = port,
                    token = derivedReverse,
                    pairedClientId = clientId,
                    identityFingerprint = peerFingerprint,
                    protocolVersion = ConnectProtocol.VERSION,
                )
            }
            val changed = existing?.copy(lastConnectedMs = 0L) != route.copy(lastConnectedMs = 0L)
            if (changed) {
                savedPcs[receiverId] = route
                persistSavedPcsLocked()
            }
            val currentDiscovered = discoveredPeers[receiverId]
            if (currentDiscovered == null || currentDiscovered.host != host || currentDiscovered.port != port) {
                discoveredPeers[receiverId] = ConnectDiscoveredPeer(
                    deviceId = receiverId,
                    deviceName = route.name,
                    platform = "pc",
                    host = host,
                    port = port,
                    identityFingerprint = peerFingerprint,
                    protocolVersion = ConnectProtocol.VERSION,
                )
            } else if (!changed) {
                return
            }
        }
        publishDevices()
    }

    internal fun refreshPeerReachability() {
        if (!_state.value.connected) probeSavedPcs()
    }

    internal fun onPeerHandoffToPc(deviceId: String) {
        val bridge = bridgeRef ?: return
        if (_state.value.connected || _state.value.connectionState.isInProgress) return
        if (AndroidConnectHost.hasActiveSessions()) return
        scope.launch(Dispatchers.Main.immediate) {
            if (bridge.isLocallyPlayingOrStarting) return@launch
            if (_state.value.connected || _state.value.connectionState.isInProgress) return@launch
            if (AndroidConnectHost.hasActiveSessions()) return@launch
            CrossControlLog.record(CrossControlLog.CAT_OWNERSHIP, "Re-attaching to PC after handoff")
            connect(deviceId, isReconnect = true)
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    // ---- Transport commands sent from Android -> PC -----------------------------

    fun play() = sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_PLAY))
    fun pause() = sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_PAUSE))
    fun togglePlayPause() = sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_TOGGLE_PLAY_PAUSE))
    fun next() = sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_NEXT))
    fun previous() = sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_PREVIOUS))

    fun seek(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _remote.update { it.copy(positionMs = clamped, anchorMs = System.currentTimeMillis() + it.clockOffsetMs) }
        sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_SEEK, positionMs = clamped))
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _remote.update { it.copy(volume = clamped) }
        sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_SET_VOLUME, volume = clamped))
    }

    fun setRepeat(repeatMode: String) {
        _remote.update { it.copy(repeatMode = repeatMode) }
        sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_SET_REPEAT, repeatMode = repeatMode))
    }

    fun setShuffle(shuffle: Boolean) {
        _remote.update { it.copy(shuffle = shuffle) }
        sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_SET_SHUFFLE, shuffle = shuffle))
    }

    fun loadQueue(
        tracks: List<ConnectTrack>,
        index: Int,
        positionMs: Long = 0L,
        play: Boolean = true,
        repeatMode: String? = null,
    ) {
        if (tracks.isEmpty()) return
        sendControl(
            ConnectClientFrame.control(
                action = ConnectProtocol.ACTION_LOAD_QUEUE,
                tracks = tracks.take(ConnectProtocol.MAX_QUEUE_ITEMS),
                index = index.coerceIn(0, tracks.lastIndex),
                positionMs = positionMs.coerceAtLeast(0L),
                play = play,
                repeatMode = repeatMode,
            ),
        )
    }

    fun updateUpcoming(tracks: List<ConnectTrack>) {
        sendControl(
            ConnectClientFrame.control(
                action = ConnectProtocol.ACTION_UPDATE_UPCOMING,
                tracks = tracks.take(ConnectProtocol.MAX_QUEUE_ITEMS),
            ),
        )
    }

    fun jumpTo(videoId: String, index: Int? = null, positionMs: Long = 0L, play: Boolean = true) {
        sendControl(
            ConnectClientFrame.control(
                action = ConnectProtocol.ACTION_JUMP_TO,
                videoId = videoId,
                index = index,
                positionMs = positionMs.coerceAtLeast(0L),
                play = play,
            ),
        )
    }

    // ---- Internals --------------------------------------------------------------

    private fun disconnectInternal(resumeHere: Boolean, preserveReconnect: Boolean = false, keepOutput: Boolean = false) {
        val generation = ++routeGeneration
        returnOutputFallbackJob?.cancel()
        returnOutputFallbackJob = null
        durationSyncJob?.cancel()
        durationSyncJob = null
        val pauseFrame = sessionFrame(ConnectClientFrame.control(ConnectProtocol.ACTION_PAUSE)).copy(clientMs = generation)
        val prevSession = session
        val prevJob = connectionJob
        val prevRemote = _remote.value
        session = null
        connectionJob = null
        activeDevice = null
        currentSessionId = null
        currentSessionEpoch = 0L

        fun clearRoute() {
            if (!keepOutput) _remote.value = PcRemotePlaybackState()
            _state.update {
                it.copy(
                    connectedDeviceId = null,
                    connectedName = null,
                    connectingDeviceId = null,
                    targetDeviceId = if (preserveReconnect) it.targetDeviceId else null,
                    connectionState = if (preserveReconnect) it.connectionState else CrossControlConnectionState.DISCONNECTED,
                    failureReason = if (preserveReconnect) it.failureReason else ConnectFailureReason.NONE,
                    reconnectAttempt = if (preserveReconnect) it.reconnectAttempt else 0,
                    error = if (preserveReconnect) it.error else null,
                )
            }
            publishDevices()
        }

        if (resumeHere && prevSession != null) {
            val trackToResume = prevRemote.track
            val pos = prevRemote.estimatedPositionMs()
            val shouldPlay = prevRemote.isPlaying
            val queueTracks = prevRemote.queue
            val repeatMode = prevRemote.repeatMode
            scope.launch {
                val confirmed = pauseBeforeReturn(prevSession, generation, "handoff_to_phone", pauseFrame)
                CrossControlLog.record(CrossControlLog.CAT_OWNERSHIP, "Return to phone: pause confirmed=$confirmed")
                prevJob?.cancel()
                withContext(Dispatchers.Main.immediate) {
                    if (generation != routeGeneration) return@withContext
                    clearRoute()
                    if (!confirmed) {
                        _state.update { it.copy(error = "PC did not confirm pause.") }
                        return@withContext
                    }
                    bridgeRef?.resumeOnPhoneFromRemote(
                        tracks = queueTracks,
                        currentTrack = trackToResume,
                        positionMs = pos,
                        play = shouldPlay,
                        repeatMode = repeatMode,
                    )
                }
            }
        } else {
            clearRoute()
            if (prevSession != null) {
                scope.launch {
                    withTimeoutOrNull(300L) {
                        runCatching { prevSession.close(CloseReason(CloseReason.Codes.NORMAL, "disconnect")) }
                    }
                    prevJob?.cancel()
                }
            } else {
                prevJob?.cancel()
            }
        }
    }

    private suspend fun handleServerFrame(
        device: SavedPcDevice,
        frame: ConnectServerFrame,
        isReconnect: Boolean = false,
    ) {
        if (currentSessionEpoch > 0L && frame.sessionEpoch > 0L && frame.sessionEpoch < currentSessionEpoch) {
            return
        }
        when (frame.type) {
            ConnectProtocol.FRAME_PAUSED -> {
                pauseReceipt?.takeIf { it.first == frame.clientMs }?.second?.complete(Unit)
            }
            ConnectProtocol.FRAME_PONG -> {
                val sent = frame.clientMs ?: return
                val now = System.currentTimeMillis()
                val rtt = (now - sent).coerceAtLeast(0L)
                if (rtt < 1_000L) {
                    _remote.update { it.copy(clockOffsetMs = frame.serverMs - (sent + rtt / 2L)) }
                }
            }
            ConnectProtocol.FRAME_ERROR -> {
                if (frame.error == "protocol_incompatible") {
                    _state.update {
                        it.copy(
                            failureReason = ConnectFailureReason.PROTOCOL_INCOMPATIBLE,
                            error = ConnectFailureReason.PROTOCOL_INCOMPATIBLE.userMessage(device.name),
                        )
                    }
                } else {
                    _state.update { it.copy(error = "PC could not apply the playback command.") }
                }
            }
            ConnectProtocol.FRAME_WELCOME -> {
                canReturnOutput = frame.canReturnOutput
                val now = System.currentTimeMillis()
                val offset = if (frame.serverMs > 0L) frame.serverMs - now else 0L
                CrossControlLog.record(CrossControlLog.CAT_OWNERSHIP, "PC is the selected playback output")
                rememberOutput(device.deviceId)
                val resolvedName = frame.deviceName?.takeIf { it.isNotBlank() } ?: device.name
                currentSessionId = frame.sessionId ?: frame.state?.sessionId
                currentSessionEpoch = maxOf(frame.sessionEpoch, frame.state?.sessionEpoch ?: 0L)
                synchronized(lock) {
                    savedPcs[device.deviceId] = device.copy(name = resolvedName, lastConnectedMs = now)
                    persistSavedPcsLocked()
                }
                val s = frame.state
                val q = frame.queue
                if (s != null) lastSeq = s.seq
                val queueItems = q?.items.orEmpty()
                val effectiveDur = resolveRemoteDurationMs(
                    track = s?.track,
                    reportedDurationMs = s?.effectiveDurationMs() ?: 0L,
                    queue = queueItems,
                )
                _remote.value = PcRemotePlaybackState(
                    active = true,
                    deviceId = device.deviceId,
                    deviceName = resolvedName,
                    track = s?.track,
                    queue = queueItems,
                    queueIndex = s?.queueIndex ?: q?.index ?: -1,
                    isPlaying = s?.isPlaying ?: false,
                    isLoading = s?.isLoading ?: false,
                    buffering = s?.buffering ?: false,
                    positionMs = s?.positionMs ?: 0L,
                    anchorMs = s?.anchorMs ?: now,
                    durationMs = effectiveDur,
                    volume = s?.volume ?: 1f,
                    repeatMode = s?.repeatMode ?: ConnectProtocol.REPEAT_OFF,
                    shuffle = s?.shuffle ?: false,
                    clockOffsetMs = offset,
                    sessionId = currentSessionId,
                    sessionEpoch = currentSessionEpoch,
                )
                scheduleDurationSyncIfMissing(s?.track?.videoId, effectiveDur)
                _state.update {
                    it.copy(
                        connectedDeviceId = device.deviceId,
                        connectedName = resolvedName,
                        connectingDeviceId = null,
                        targetDeviceId = device.deviceId,
                        connectionState = CrossControlConnectionState.CONNECTED,
                        failureReason = ConnectFailureReason.NONE,
                        reconnectAttempt = 0,
                        error = null,
                    )
                }
                publishDevices()

                val loadFrame = withContext(Dispatchers.Main.immediate) {
                    val bridge = bridgeRef ?: return@withContext null
                    val snap = bridge.localQueueSnapshot()
                    val playing = bridge.isLocallyPlayingOrStarting
                    if (isReconnect || (!playing && s?.track != null && !frame.controlsPeer)) {
                        return@withContext null
                    }
                    if (snap == null || snap.tracks.isEmpty()) {
                        if (snap?.hasOnlyLocalUnplayableTrack == true && playing) {
                            disconnect(false)
                            _state.update { it.copy(error = "This local file cannot be played on the PC.") }
                        }
                        return@withContext null
                    }
                    ConnectClientFrame.control(
                        action = ConnectProtocol.ACTION_LOAD_QUEUE,
                        tracks = snap.tracks,
                        index = snap.index,
                        positionMs = snap.positionMs,
                        play = snap.playing,
                        repeatMode = snap.repeatMode,
                    )
                }
                if (loadFrame != null) {
                    val stopped = bridgeRef?.pauseLocalAndConfirm() == true
                    if (stopped) {
                        sendFrame(loadFrame)
                    } else {
                        disconnect(false)
                        _state.update { it.copy(error = "Phone did not confirm pause. Playback stayed on this device.") }
                    }
                } else if (!isReconnect && frame.controlsPeer && session != null) {
                    sendFrame(ConnectClientFrame.control(ConnectProtocol.ACTION_CLAIM_OUTPUT))
                }
            }
            ConnectProtocol.FRAME_QUEUE -> {
                val q = frame.queue ?: return
                _remote.update { prev ->
                    val resolvedDur = resolveRemoteDurationMs(
                        track = prev.track,
                        reportedDurationMs = prev.durationMs,
                        queue = q.items,
                        previous = prev,
                    )
                    prev.copy(queue = q.items, queueIndex = q.index, durationMs = resolvedDur)
                }
            }
            ConnectProtocol.FRAME_STATE -> {
                val s = frame.state ?: return
                if (s.seq > 0L && s.seq < lastSeq) return
                if (s.seq > 0L) lastSeq = s.seq
                val effectiveDur = s.effectiveDurationMs()
                var resolvedForSync = 0L
                _remote.update { prev ->
                    val preservedDur = resolveRemoteDurationMs(
                        track = s.track,
                        reportedDurationMs = effectiveDur,
                        queue = prev.queue,
                        previous = prev,
                    )
                    resolvedForSync = preservedDur
                    prev.copy(
                        track = s.track,
                        queueIndex = s.queueIndex,
                        isPlaying = s.isPlaying,
                        isLoading = s.isLoading,
                        buffering = s.buffering,
                        positionMs = s.positionMs,
                        anchorMs = s.anchorMs,
                        durationMs = preservedDur,
                        volume = s.volume,
                        repeatMode = s.repeatMode,
                        shuffle = s.shuffle,
                    )
                }
                scheduleDurationSyncIfMissing(s.track?.videoId, resolvedForSync)
            }
        }
    }

    private fun resolveRemoteDurationMs(
        track: ConnectTrack?,
        reportedDurationMs: Long,
        queue: List<ConnectTrack>,
        previous: PcRemotePlaybackState? = null,
    ): Long {
        if (reportedDurationMs > 0L) return reportedDurationMs
        val videoId = track?.videoId?.takeIf { it.isNotBlank() } ?: return 0L
        track.durationMs?.takeIf { it > 0L }?.let { return it }
        if (previous != null && previous.track?.videoId == videoId && previous.durationMs > 0L) {
            return previous.durationMs
        }
        queue.firstOrNull { it.videoId == videoId }?.durationMs?.takeIf { it > 0L }?.let { return it }
        bridgeRef?.findDurationInLocalQueue(videoId)?.takeIf { it > 0L }?.let { return it }
        return 0L
    }

    private fun scheduleDurationSyncIfMissing(videoId: String?, durationMs: Long) {
        if (videoId.isNullOrBlank() || durationMs > 0L) {
            durationSyncJob?.cancel()
            durationSyncJob = null
            return
        }
        if (durationSyncJob?.isActive == true) return
        val generation = routeGeneration
        durationSyncJob = scope.launch {
            repeat(4) {
                delay(1_000L)
                if (routeGeneration != generation) return@launch
                val current = _remote.value
                if (!current.active || current.track?.videoId != videoId || current.effectiveDurationMs() > 0L) {
                    return@launch
                }
                sendFrame(ConnectClientFrame.sync())
            }
        }
    }

    private fun probeSavedPcs() {
        val snapshot = synchronized(lock) { savedPcs.values.toList() }
        if (snapshot.isEmpty() || !probing.compareAndSet(false, true)) return
        scope.launch {
            for (saved in snapshot) {
                if (saved.requiresRepair) continue
                val online = runCatching {
                    val res = kotlinx.coroutines.withTimeout(3_500L) {
                        httpClient.get("http://${saved.host}:${saved.port}/connect/info")
                    }
                    if (res.status.isSuccess()) {
                        val info = json.decodeFromString<ConnectHostInfo>(res.bodyAsText())
                        if (info.deviceId != saved.deviceId) return@runCatching false
                        if (info.protocolVersion < ConnectProtocol.MIN_SUPPORTED_VERSION) return@runCatching false
                        val fp = ConnectPairLink.normalizeFingerprint(info.identityFingerprint).orEmpty()
                        if (fp.isNotBlank() && saved.identityFingerprint.isNotBlank() &&
                            !ConnectCrypto.constantTimeEquals(fp, saved.identityFingerprint)
                        ) {
                            return@runCatching false
                        }
                        onPeerDiscovered(
                            ConnectDiscoveredPeer(
                                deviceId = info.deviceId,
                                deviceName = info.deviceName.ifBlank { saved.name },
                                platform = info.platform,
                                host = saved.host,
                                port = saved.port,
                                identityFingerprint = fp,
                                protocolVersion = info.protocolVersion,
                            ),
                        )
                        true
                    } else false
                }.getOrDefault(false)
                if (!online) reachablePeers.remove(saved.deviceId)
                else if (reachablePeers.add(saved.deviceId)) {
                    withContext(Dispatchers.Main.immediate) { restoreOutput(saved.deviceId) }
                }
            }
        }.invokeOnCompletion { probing.set(false) }
    }

    fun selectLocalOutput() {
        if (session == null) {
            takeLocalOwnership()
            return
        }
        val remoteId = _remote.value.deviceId
        if (!canReturnOutput || (remoteId != null && AndroidConnectHost.hasActiveSessionFor(remoteId))) {
            disconnect(resumeHere = true)
            return
        }
        val targetGeneration = routeGeneration
        sendControl(ConnectClientFrame.control(ConnectProtocol.ACTION_PLAY_ON_CONTROLLER))
        returnOutputFallbackJob?.cancel()
        returnOutputFallbackJob = scope.launch {
            delay(RETURN_OUTPUT_FALLBACK_MS)
            if (routeGeneration == targetGeneration && _remote.value.active) {
                withContext(Dispatchers.Main.immediate) {
                    if (routeGeneration == targetGeneration && _remote.value.active) {
                        disconnect(resumeHere = true)
                    }
                }
            }
        }
    }

    private fun sendControl(frame: ConnectClientFrame) {
        val active = session ?: run {
            if (frame.type == ConnectProtocol.FRAME_CONTROL) {
                _state.update { it.copy(error = "PC is unreachable. Reconnect in Cross Control Settings.") }
            }
            return
        }
        scope.launch { sendRaw(active, frame) }
    }

    private suspend fun pauseBeforeReturn(
        socket: ConnectSecureChannel.SecureSession,
        generation: Long,
        reason: String,
        pause: ConnectClientFrame,
    ): Boolean {
        val receipt = CompletableDeferred<Unit>()
        pauseReceipt = generation to receipt
        return try {
            confirmHandoff(
                pauseAndFlush = {
                    socket.sendEncrypted(json.encodeToString(pause))
                    socket.raw.flush()
                    receipt.await()
                },
                close = { socket.close(CloseReason(CloseReason.Codes.NORMAL, reason)) },
            )
        } finally {
            if (pauseReceipt?.first == generation) pauseReceipt = null
        }
    }

    private suspend fun sendFrame(frame: ConnectClientFrame) {
        val active = session ?: return
        sendRaw(active, frame)
    }

    private fun sessionFrame(frame: ConnectClientFrame): ConnectClientFrame =
        if (frame.type != ConnectProtocol.FRAME_CONTROL) frame else frame.copy(
            sessionId = currentSessionId,
            sessionEpoch = currentSessionEpoch.takeIf { it > 0L },
            commandId = frame.commandId ?: UUID.randomUUID().toString(),
        )

    private suspend fun sendRaw(target: ConnectSecureChannel.SecureSession, frame: ConnectClientFrame) {
        if (session !== target) return
        sendOnSession(
            send = { target.sendEncrypted(json.encodeToString(sessionFrame(frame))) },
            onFailure = { error ->
                CrossControlLog.record(CrossControlLog.CAT_CONNECTION, "Send failed: ${error.javaClass.simpleName}", currentSessionId)
                target.raw.coroutineContext[Job]?.cancel()
            },
        )
    }

    private fun publishDevices() {
        val st = _state.value
        fun deviceConnectionState(id: String): Pair<CrossControlConnectionState, ConnectFailureReason> = when {
            st.connectedDeviceId == id -> CrossControlConnectionState.CONNECTED to ConnectFailureReason.NONE
            st.targetDeviceId == id -> st.connectionState to st.failureReason
            st.connectingDeviceId == id -> CrossControlConnectionState.CONNECTING to ConnectFailureReason.NONE
            else -> CrossControlConnectionState.DISCONNECTED to ConnectFailureReason.NONE
        }
        val merged = synchronized(lock) {
            val byId = LinkedHashMap<String, PcConnectDevice>()
            for (d in discoveredPeers.values) {
                val saved = savedPcs[d.deviceId]
                val (connState, failReason) = deviceConnectionState(d.deviceId)
                val fp = saved?.identityFingerprint?.takeIf { it.isNotBlank() } ?: d.identityFingerprint
                byId[d.deviceId] = PcConnectDevice(
                    id = d.deviceId,
                    name = d.deviceName,
                    host = d.host,
                    port = d.port,
                    paired = saved != null,
                    online = true,
                    connecting = connState.isInProgress,
                    connected = connState == CrossControlConnectionState.CONNECTED,
                    connectionState = connState,
                    failureReason = failReason,
                    requiresRepair = saved?.requiresRepair == true,
                    shortFingerprint = if (fp.isNotBlank()) ConnectCrypto.formatShortFingerprint(fp) else "",
                )
            }
            for (s in savedPcs.values) {
                if (s.deviceId !in byId) {
                    val (connState, failReason) = deviceConnectionState(s.deviceId)
                    byId[s.deviceId] = PcConnectDevice(
                        id = s.deviceId,
                        name = s.name,
                        host = s.host,
                        port = s.port,
                        paired = true,
                        online = connState == CrossControlConnectionState.CONNECTED,
                        connecting = connState.isInProgress,
                        connected = connState == CrossControlConnectionState.CONNECTED,
                        connectionState = connState,
                        failureReason = failReason,
                        requiresRepair = s.requiresRepair,
                        shortFingerprint = if (s.identityFingerprint.isNotBlank()) {
                            ConnectCrypto.formatShortFingerprint(s.identityFingerprint)
                        } else "",
                    )
                }
            }
            byId.values.sortedWith(
                compareByDescending<PcConnectDevice> { it.connected }
                    .thenByDescending { it.online }
                    .thenByDescending { it.paired }
                    .thenBy { it.name.lowercase() },
            )
        }
        _state.update { it.copy(devices = merged) }
    }

    private fun loadSavedPcs() {
        val list = AndroidConnectStore.loadSavedPcs()
        synchronized(lock) {
            savedPcs.clear()
            list.forEach { savedPcs[it.deviceId] = it }
        }
    }

    private fun persistSavedPcsLocked() {
        AndroidConnectStore.saveSavedPcs(savedPcs.values.toList())
    }
}
