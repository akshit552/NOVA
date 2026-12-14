package com.music.bitchord.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.connect.AndroidConnectHost
import com.music.bitchord.data.connect.ConnectPairedClient
import com.music.bitchord.data.connect.ConnectPairDeepLink
import com.music.bitchord.data.connect.ConnectProtocol
import com.music.bitchord.data.connect.CrossControlConnectionState
import com.music.bitchord.data.connect.DesktopConnectController
import com.music.bitchord.data.connect.PcConnectDevice
import com.music.bitchord.ui.components.QrCode

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CrossControlSettingsScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    val receiverEnabled by AndroidConnectHost.enabled.collectAsStateWithLifecycle()
    val autoRotatePin by AndroidConnectHost.autoRotatePin.collectAsStateWithLifecycle()
    val hostState by AndroidConnectHost.state.collectAsStateWithLifecycle()

    val controllerState by DesktopConnectController.state.collectAsStateWithLifecycle()
    val remoteState by DesktopConnectController.remote.collectAsStateWithLifecycle()
    val autoReconnect by DesktopConnectController.autoReconnect.collectAsStateWithLifecycle()
    val deepLink by ConnectPairDeepLink.pending.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        val stopDiscovery = DesktopConnectController.discover()
        onDispose { stopDiscovery() }
    }

    var deviceNameDraft by remember(hostState.deviceName) { mutableStateOf(hostState.deviceName) }
    var customPinDraft by remember(hostState.pin) { mutableStateOf(hostState.pin) }
    var pinFeedback by remember { mutableStateOf<String?>(null) }

    var manualInput by remember { mutableStateOf("") }
    var manualPin by remember { mutableStateOf("") }

    var pinTargetDevice by remember { mutableStateOf<PcConnectDevice?>(null) }
    var pinDialogInput by remember { mutableStateOf("") }

    LaunchedEffect(deepLink) {
        val pending = deepLink ?: return@LaunchedEffect
        manualInput = pending.toUriString()
        manualPin = pending.pin.orEmpty()
        DesktopConnectController.pairWithLink(pending.toUriString(), pending.pin.orEmpty())
        ConnectPairDeepLink.handled()
    }

    fun copyText(label: String, text: String) {
        clipboard.setText(AnnotatedString(text))
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 0.dp,
                end = 0.dp,
                top = contentPadding.calculateTopPadding(),
                bottom = contentPadding.calculateBottomPadding() + 28.dp,
            ),
    ) {
        // ── Receiver & behavior toggles ────────────────────────────────────────
        SettingsGroup(topSpacing = 14.dp) {
            val statusLine = buildString {
                if (!receiverEnabled) {
                    append("Off")
                } else if (hostState.running) {
                    val primary = hostState.primaryAddress
                    append(if (primary != null) "Listening on $primary:${hostState.port}" else "Listening on port ${hostState.port}")
                    if (hostState.mdnsActive) append(" · mDNS active")
                } else {
                    append(hostState.error ?: "Waiting for playback service")
                }
            }
            SettingsRow(
                icon = Icons.Rounded.Devices,
                title = "Allow remote control on local network",
                subtitle = statusLine,
                trailing = {
                    Switch(
                        checked = receiverEnabled,
                        onCheckedChange = { AndroidConnectHost.setEnabled(it) },
                    )
                },
            )
            RowDivider()
            SettingsRow(
                icon = Icons.Rounded.Sync,
                title = "Auto-reconnect on disconnect",
                subtitle = "Automatically retry if an active Cross Control session drops unexpectedly",
                trailing = {
                    Switch(
                        checked = autoReconnect,
                        onCheckedChange = { DesktopConnectController.setAutoReconnect(it) },
                    )
                },
            )
            RowDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Phone name shown on PC",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = deviceNameDraft,
                        onValueChange = { if (it.length <= 48) deviceNameDraft = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Device name") },
                    )
                    val trimmedName = deviceNameDraft.trim()
                    val dirty = trimmedName.isNotEmpty() && trimmedName != hostState.deviceName
                    FilledTonalButton(
                        onClick = {
                            AndroidConnectHost.setDeviceName(trimmedName)
                            Toast.makeText(context, "Device name saved", Toast.LENGTH_SHORT).show()
                        },
                        enabled = dirty,
                    ) {
                        Text("Save")
                    }
                }
            }
        }

        // ── Error / pairing feedback banner ────────────────────────────────────
        controllerState.error?.let { err ->
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { DesktopConnectController.clearError() },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // ── Play on PC (Outgoing controller) ───────────────────────────────────
        SettingsGroup(
            header = "Play on PC",
            footer = "Control Nova Desktop from this phone and hand audio back and forth without losing your queue.",
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = when {
                            controllerState.connected -> "Connected to ${controllerState.connectedName ?: "PC"}"
                            controllerState.pairing -> "Pairing with PC..."
                            controllerState.discovering -> "Scanning local network..."
                            else -> "Desktop devices"
                        },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (remoteState.active) {
                            remoteState.track?.title?.let { "Playing \"$it\" on PC" } ?: "Output routed to PC"
                        } else {
                            "Discovers Nova Desktop over Wi-Fi, hotspot, or Tailscale"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (controllerState.discovering || controllerState.pairing) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                IconButton(onClick = {
                    DesktopConnectController.clearError()
                    AndroidConnectHost.sendUdpProbe()
                    Toast.makeText(context, "Scanning local network...", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh scan",
                    )
                }
            }

            if (controllerState.devices.isEmpty()) {
                Text(
                    text = "Looking for Nova Desktop on this network...\nMake sure Nova Desktop is open and Cross Control is enabled, or pair manually below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                controllerState.devices.forEachIndexed { index, device ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                    PcDeviceRow(
                        device = device,
                        onConnect = { DesktopConnectController.connect(device.id) },
                        onDisconnect = { DesktopConnectController.disconnect(resumeHere = false) },
                        onPlayHere = { DesktopConnectController.disconnect(resumeHere = true) },
                        onCancel = { DesktopConnectController.cancelConnect() },
                        onPairPin = {
                            pinTargetDevice = device
                            pinDialogInput = ""
                        },
                        onPairPrompt = {
                            DesktopConnectController.pairWithPrompt(
                                host = device.host,
                                port = device.port,
                                nameHint = device.name,
                                expectedFingerprint = null,
                            )
                        },
                        onForget = { DesktopConnectController.forgetDevice(device.id) },
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Manual address or pairing link",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = manualInput,
                    onValueChange = { manualInput = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("192.168.1.50:17420 or bitchord-connect://pair?...") },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = manualPin,
                        onValueChange = { next ->
                            manualPin = next.filter(Char::isDigit).take(ConnectProtocol.MAX_PIN_LENGTH)
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("PIN (blank for PC approval)") },
                    )
                    Button(
                        onClick = {
                            DesktopConnectController.pairWithLink(manualInput, manualPin)
                        },
                        enabled = manualInput.isNotBlank() && !controllerState.pairing,
                    ) {
                        Text("Pair & Connect")
                    }
                }
            }
        }

        // ── Pair a PC (Incoming receiver PIN, addresses & QR) ─────────────────
        SettingsGroup(
            header = "Pair from Desktop",
            footer = "In Nova Desktop, open Settings -> Cross Control Settings -> Play on Phone and enter this PIN, scan the QR, or paste the pairing link.",
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "PAIRING PIN (SAVED ACROSS RESTARTS)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        val formattedPin = hostState.pin.ifBlank { "------" }
                            .chunked(3)
                            .joinToString("  ")
                        Text(
                            text = formattedPin,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 2.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(onClick = { AndroidConnectHost.refreshNetwork() }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh addresses",
                        )
                    }
                }

                // Custom PIN + Save + Random
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = customPinDraft,
                        onValueChange = { next ->
                            customPinDraft = next.filter(Char::isDigit).take(ConnectProtocol.MAX_PIN_LENGTH)
                            pinFeedback = null
                        },
                        singleLine = true,
                        label = { Text("Custom PIN (6-12 digits)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            val result = AndroidConnectHost.setCustomPin(customPinDraft)
                            result.onSuccess {
                                pinFeedback = "PIN updated"
                            }.onFailure { err ->
                                pinFeedback = err.message ?: "Invalid PIN"
                            }
                        },
                        enabled = customPinDraft.length >= ConnectProtocol.MIN_PIN_LENGTH && customPinDraft != hostState.pin,
                    ) {
                        Text("Save")
                    }
                    OutlinedButton(onClick = {
                        val next = AndroidConnectHost.rotatePin()
                        customPinDraft = next
                        pinFeedback = "New random PIN generated"
                    }) {
                        Text("Random")
                    }
                }
                pinFeedback?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Auto-rotate PIN after each pairing",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = autoRotatePin,
                        onCheckedChange = { AndroidConnectHost.setAutoRotatePin(it) },
                    )
                }

                if (hostState.shortFingerprint.isNotBlank()) {
                    Text(
                        text = "Device key: ${hostState.shortFingerprint}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Manual addresses + QR code side by side when available
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Manual address (LAN / Tailscale):",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (hostState.addresses.isEmpty()) {
                            Text(
                                text = "No local IPv4 address found",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            hostState.addresses.forEach { addr ->
                                val hostPort = "$addr:${hostState.port}"
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = hostPort,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { copyText("Address", hostPort) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("Copy")
                                    }
                                }
                            }
                        }
                    }

                    hostState.pairLink?.let { link ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White)
                                    .padding(6.dp),
                            ) {
                                QrCode(
                                    content = link,
                                    size = 104.dp,
                                    foreground = Color.Black,
                                    background = Color.White,
                                    quietZone = 1.dp,
                                )
                            }
                            Text(
                                text = "Pairing QR",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                hostState.pairLink?.let { link ->
                    Button(
                        onClick = { copyText("Pairing link", link) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Copy pairing link")
                    }
                }
            }
        }

        // ── Paired desktop controllers ─────────────────────────────────────────
        SettingsGroup(
            header = "Paired Desktop controllers (${hostState.pairedClients.size})",
            footer = "Once paired, a PC in this list can control playback here without entering the PIN again.",
        ) {
            if (hostState.pairedClients.isEmpty()) {
                Text(
                    text = "No PCs paired yet. Once paired, Nova Desktop reconnects automatically without entering the PIN again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            } else {
                hostState.pairedClients.forEachIndexed { index, client ->
                    if (index > 0) RowDivider()
                    PairedClientRow(
                        client = client,
                        isConnected = hostState.connectedClients.any { it.clientId == client.clientId },
                        onDisconnect = {
                            hostState.connectedClients
                                .firstOrNull { it.clientId == client.clientId }
                                ?.let { AndroidConnectHost.disconnectSession(it.sessionId) }
                        },
                        onRevoke = { AndroidConnectHost.revokeClient(client.clientId) },
                    )
                }
            }
        }
    }

    // PIN dialog for pairing with a discovered PC
    val dialogDevice = pinTargetDevice
    if (dialogDevice != null) {
        AlertDialog(
            onDismissRequest = { pinTargetDevice = null },
            title = { Text("Pair with ${dialogDevice.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter the Pairing PIN shown on Nova Desktop (${dialogDevice.host}:${dialogDevice.port}) under Settings -> Cross Control Settings.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = pinDialogInput,
                        onValueChange = { next ->
                            pinDialogInput = next.filter(Char::isDigit).take(ConnectProtocol.MAX_PIN_LENGTH)
                        },
                        singleLine = true,
                        label = { Text("Desktop Pairing PIN") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val pin = pinDialogInput
                        pinTargetDevice = null
                        DesktopConnectController.pairWithPin(
                            host = dialogDevice.host,
                            port = dialogDevice.port,
                            pin = pin,
                            nameHint = dialogDevice.name,
                        )
                    },
                    enabled = pinDialogInput.length >= ConnectProtocol.MIN_PIN_LENGTH,
                ) {
                    Text("Pair")
                }
            },
            dismissButton = {
                TextButton(onClick = { pinTargetDevice = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PcDeviceRow(
    device: PcConnectDevice,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onPlayHere: () -> Unit,
    onCancel: () -> Unit,
    onPairPin: () -> Unit,
    onPairPrompt: () -> Unit,
    onForget: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Computer,
                contentDescription = null,
                tint = if (device.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (device.connected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusText = buildString {
                    append("${device.host}:${device.port}")
                    when {
                        device.connected -> append(" · Connected")
                        device.connectionState == CrossControlConnectionState.RECONNECTING -> append(" · Reconnecting...")
                        device.connecting -> append(" · Connecting...")
                        device.requiresRepair -> append(" · Pair again (v2 upgrade)")
                        device.failureReason.name != "NONE" -> append(" · ${device.failureReason.userMessage(device.name)}")
                        device.paired && device.online -> append(" · Paired · Online")
                        device.paired -> append(" · Paired · Offline")
                        device.online -> append(" · Online")
                    }
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (device.connected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                device.connected -> {
                    Button(onClick = onPlayHere, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text("Play here")
                    }
                    OutlinedButton(onClick = onDisconnect, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text("Disconnect")
                    }
                }
                device.connecting -> {
                    OutlinedButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text("Cancel")
                    }
                }
                device.paired && !device.requiresRepair -> {
                    Button(onClick = onConnect, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text("Connect")
                    }
                    OutlinedButton(
                        onClick = onForget,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("Forget")
                    }
                }
                else -> {
                    Button(onClick = onPairPin, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text("Enter PIN")
                    }
                    FilledTonalButton(onClick = onPairPrompt, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text("Approve on PC")
                    }
                    if (device.paired) {
                        OutlinedButton(
                            onClick = onForget,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text("Forget")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairedClientRow(
    client: ConnectPairedClient,
    isConnected: Boolean,
    onDisconnect: () -> Unit,
    onRevoke: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Computer,
            contentDescription = null,
            tint = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = client.clientName,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val details = buildString {
                if (isConnected) append("Connected now") else append("Paired")
                if (client.identityFingerprint.isNotBlank()) {
                    append(" · ${client.identityFingerprint.take(12)}")
                }
                if (client.requiresRepair) append(" · Needs re-pair")
            }
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isConnected) {
            TextButton(onClick = onDisconnect) { Text("Disconnect") }
        }
        IconButton(onClick = onRevoke) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Revoke",
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
fun CrossControlPairApprovalDialog() {
    val request by AndroidConnectHost.pendingPairRequest.collectAsStateWithLifecycle()
    val pending = request ?: return
    AlertDialog(
        onDismissRequest = { AndroidConnectHost.respondToPairRequest(pending.requestId, false) },
        title = { Text("Allow ${pending.clientName}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${pending.clientName} (${pending.remoteAddress}) wants to pair and control Nova on this device.")
                if (pending.clientFingerprint.isNotBlank()) {
                    Text(
                        text = "Device key: ${pending.clientFingerprint}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { AndroidConnectHost.respondToPairRequest(pending.requestId, true) }) {
                Text("Allow")
            }
        },
        dismissButton = {
            TextButton(onClick = { AndroidConnectHost.respondToPairRequest(pending.requestId, false) }) {
                Text("Decline")
            }
        },
    )
}
