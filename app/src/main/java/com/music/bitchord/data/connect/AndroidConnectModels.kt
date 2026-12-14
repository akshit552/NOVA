package com.music.bitchord.data.connect

import android.content.Intent
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

@Serializable
data class ConnectPairedClient(
    val clientId: String,
    val clientName: String,
    val platform: String = "pc",
    val token: String,
    val pairedAtMs: Long = System.currentTimeMillis(),
    val identityFingerprint: String = "",
    val protocolVersion: Int = ConnectProtocol.VERSION,
) {
    val requiresRepair: Boolean
        get() = protocolVersion < ConnectProtocol.MIN_SUPPORTED_VERSION || identityFingerprint.isBlank()
}

data class ConnectConnectedClient(
    val sessionId: String,
    val clientId: String,
    val clientName: String,
    val remoteAddress: String,
    val connectedAtMs: Long,
    val receiverId: String? = null,
)

data class ConnectPendingPairRequest(
    val requestId: String,
    val clientId: String,
    val clientName: String,
    val platform: String,
    val remoteAddress: String,
    val requestedAtMs: Long = System.currentTimeMillis(),
    val clientFingerprint: String = "",
)

data class ConnectDiscoveredPeer(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val port: Int,
    val identityFingerprint: String = "",
    val protocolVersion: Int = ConnectProtocol.VERSION,
)

@Serializable
data class SavedPcDevice(
    val deviceId: String,
    val name: String,
    val host: String,
    val port: Int = ConnectProtocol.DEFAULT_PORT,
    val token: String,
    val lastConnectedMs: Long = 0L,
    val pairedClientId: String? = null,
    val identityFingerprint: String = "",
    val protocolVersion: Int = ConnectProtocol.VERSION,
) {
    val requiresRepair: Boolean
        get() = protocolVersion < ConnectProtocol.MIN_SUPPORTED_VERSION || identityFingerprint.isBlank()
}

data class PcConnectDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val paired: Boolean,
    val online: Boolean,
    val connecting: Boolean,
    val connected: Boolean,
    val connectionState: CrossControlConnectionState = when {
        connected -> CrossControlConnectionState.CONNECTED
        connecting -> CrossControlConnectionState.CONNECTING
        else -> CrossControlConnectionState.DISCONNECTED
    },
    val failureReason: ConnectFailureReason = ConnectFailureReason.NONE,
    val requiresRepair: Boolean = false,
    val shortFingerprint: String = "",
)

data class PcRemotePlaybackState(
    val active: Boolean = false,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val track: ConnectTrack? = null,
    val queue: List<ConnectTrack> = emptyList(),
    val queueIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0L,
    val anchorMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1f,
    val repeatMode: String = ConnectProtocol.REPEAT_OFF,
    val shuffle: Boolean = false,
    val clockOffsetMs: Long = 0L,
    val sessionId: String? = null,
    val sessionEpoch: Long = 0L,
) {
    fun effectiveDurationMs(): Long =
        durationMs.takeIf { it > 0L } ?: track?.durationMs?.takeIf { it > 0L } ?: 0L

    fun estimatedPositionMs(nowMs: Long = System.currentTimeMillis()): Long {
        if (!active) return 0L
        if (!isPlaying || isLoading || buffering) return positionMs.coerceAtLeast(0L)
        val serverNow = nowMs + clockOffsetMs
        val elapsed = (serverNow - anchorMs).coerceAtLeast(0L)
        val est = positionMs.coerceAtLeast(0L) + elapsed
        val cap = effectiveDurationMs()
        return if (cap > 0L) est.coerceAtMost(cap) else est
    }
}

/** Incoming `bitchord-connect://pair?...` deep link delivered to MainActivity. */
object ConnectPairDeepLink {
    private val _pending = MutableStateFlow<ConnectPairLink?>(null)
    val pending: StateFlow<ConnectPairLink?> = _pending.asStateFlow()

    fun consume(intent: Intent?) {
        val data = intent?.data ?: return
        val scheme = data.scheme ?: return
        if (
            !scheme.equals(ConnectProtocol.LINK_SCHEME, ignoreCase = true) &&
            !scheme.equals("nova-connect", ignoreCase = true)
        ) {
            return
        }
        val link = ConnectPairLink.parse(data.toString()) ?: return
        _pending.value = link
    }

    fun handled() {
        _pending.value = null
    }
}

fun Song.toConnectTrack(durationMs: Long = 0L): ConnectTrack = ConnectTrack(
    videoId = videoId,
    title = title,
    artist = artist,
    albumName = albumName,
    thumbnailUrl = thumbnailUrl,
    durationMs = durationMs.takeIf { it > 0L } ?: durationMillis().takeIf { it > 0L },
    isVideo = isVideo,
    fromAutoplay = queueTier == QueueTier.AUTOPLAY || fromAutoplay,
)

fun ConnectTrack.toAndroidConnectSong(): Song = Song(
    videoId = videoId,
    title = title,
    artist = artist,
    thumbnailUrl = thumbnailUrl,
    durationText = durationMs?.takeIf { it > 0L }?.let(::formatDurationMs),
    albumName = albumName,
    isVideo = isVideo,
    isVideoOrigin = isVideo,
    queueTier = if (fromAutoplay) QueueTier.AUTOPLAY else QueueTier.CONTEXT,
)

internal fun formatDurationMs(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, mins, secs)
    } else {
        "%d:%02d".format(mins, secs)
    }
}

internal fun discoverLocalIpv4Addresses(): List<String> =
    discoverNetworkIpv4Addresses()
        .map { it.hostAddress.orEmpty() }
        .filter { it.isNotBlank() }
        .distinct()
        .sortedWith(compareBy(::addressPriority, { it }))

internal fun discoverBroadcastAddresses(): List<InetAddress> = runCatching {
    val result = linkedSetOf<InetAddress>()
    val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
    while (ifaces.hasMoreElements()) {
        val iface = ifaces.nextElement()
        if (!iface.isUp || iface.isLoopback || isVirtualOrBridgeInterface(iface)) continue
        for (ifa in iface.interfaceAddresses) {
            val bcast = ifa.broadcast
            if (bcast is Inet4Address && !bcast.isLoopbackAddress) {
                result += bcast
            }
        }
    }
    result += InetAddress.getByName("255.255.255.255")
    result.toList()
}.getOrDefault(listOf(InetAddress.getByName("255.255.255.255")))

private fun discoverNetworkIpv4Addresses(): List<Inet4Address> = runCatching {
    val result = mutableListOf<Inet4Address>()
    val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
    while (ifaces.hasMoreElements()) {
        val iface = ifaces.nextElement()
        if (!iface.isUp || iface.isLoopback) continue
        if (isVirtualOrBridgeInterface(iface) && !isTailscaleInterface(iface)) continue
        if (iface.isPointToPoint && !isTailscaleInterface(iface)) continue
        val addrs = iface.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                result += addr
            }
        }
    }
    result
}.getOrDefault(emptyList())

private fun isVirtualOrBridgeInterface(iface: NetworkInterface): Boolean {
    val n = "${iface.name} ${iface.displayName}".lowercase()
    return n.startsWith("docker") ||
        n.startsWith("br-") ||
        n.startsWith("veth") ||
        n.startsWith("virbr") ||
        n.startsWith("vboxnet") ||
        n.startsWith("vmnet") ||
        n.startsWith("cni") ||
        n.startsWith("flannel") ||
        n.startsWith("kube")
}

private fun isTailscaleInterface(iface: NetworkInterface): Boolean {
    val n = "${iface.name} ${iface.displayName}".lowercase()
    return "tailscale" in n || "zerotier" in n || "wireguard" in n || "tun" in n
}

private fun addressPriority(ip: String): Int = when {
    ip.startsWith("192.168.") -> 0
    ip.startsWith("10.") -> 1
    ip.startsWith("172.") -> 2
    ip.startsWith("100.") -> 3
    else -> 4
}
