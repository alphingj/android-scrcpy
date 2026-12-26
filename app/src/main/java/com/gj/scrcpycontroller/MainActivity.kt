package com.gj.scrcpycontroller

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gj.scrcpycontroller.net.DiscoveredEndpoint
import com.gj.scrcpycontroller.net.SavedDevice

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val viewModel: MainViewModel = viewModel()
                val connection by viewModel.connectionState.collectAsStateWithLifecycle()
                if (connection is MainViewModel.ConnectionState.Connected) {
                    MirrorScreen(viewModel)
                } else {
                    ControllerScreen(viewModel)
                }
            }
        }
    }
}

@Composable
private fun rememberLocalNetworkGate(viewModel: MainViewModel): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.showNotice("Local network permission is required to connect over Wi-Fi or scan the network.")
        }
    }
    return { action ->
        // Local network protection and its runtime permission only exist on
        // API 37 (Android 17) and newer. Requesting it on API 36 fails because
        // the platform does not know the permission.
        val granted = Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            action()
        } else {
            pending = action
            launcher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }
}

@Composable
private fun ControllerScreen(viewModel: MainViewModel) {
    val devices by viewModel.devices.collectAsStateWithLifecycle()
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val savedDevices by viewModel.savedDevices.collectAsStateWithLifecycle()
    val lastHost by viewModel.lastHost.collectAsStateWithLifecycle()
    val lastPort by viewModel.lastPort.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val discovery by viewModel.discovery.collectAsStateWithLifecycle()
    val pairing by viewModel.pairing.collectAsStateWithLifecycle()
    val runWithLocalNetwork = rememberLocalNetworkGate(viewModel)

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Scrcpy Controller", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Connect the target phone with a USB OTG cable. USB debugging must be enabled.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "USB devices",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { viewModel.refreshDevices() }) {
                    Text("Refresh")
                }
            }

            if (devices.isEmpty()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "No ADB device found. Check the OTG cable and that USB debugging is on, then tap Refresh.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                for (device in devices) {
                    DeviceRow(device = device, onConnect = { viewModel.onConnectClicked(device) })
                }
            }

            notice?.let { message ->
                NoticeCard(message = message, onDismiss = { viewModel.dismissNotice() })
            }

            WirelessCard(
                savedDevices = savedDevices,
                lastHost = lastHost,
                lastPort = lastPort,
                viewModel = viewModel,
                runWithLocalNetwork = runWithLocalNetwork,
            )
            PairingCard(
                lastHost = lastHost,
                pairing = pairing,
                viewModel = viewModel,
                runWithLocalNetwork = runWithLocalNetwork,
            )
            DiscoveryCard(
                discovery = discovery,
                viewModel = viewModel,
                runWithLocalNetwork = runWithLocalNetwork,
            )
            SettingsCard(settings = settings, viewModel = viewModel)
            StatusCard(connection = connection, onDisconnect = { viewModel.disconnect() })
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun DeviceRow(device: UsbDevice, onConnect: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val name = listOfNotNull(device.manufacturerName, device.productName)
                    .joinToString(" ")
                    .ifBlank { "USB device" }
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text(
                    "VID %04X  PID %04X".format(device.vendorId, device.productId),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = onConnect) {
                Text("Connect")
            }
        }
    }
}

@Composable
private fun NoticeCard(message: String, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun WirelessCard(
    savedDevices: List<SavedDevice>,
    lastHost: String,
    lastPort: String,
    viewModel: MainViewModel,
    runWithLocalNetwork: (() -> Unit) -> Unit,
) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("5555") }
    LaunchedEffect(lastHost, lastPort) {
        if (host.isBlank() && lastHost.isNotBlank()) host = lastHost
        if (port == "5555" && lastPort.isNotBlank()) port = lastPort
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Wireless ADB (Wi-Fi)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Enter the target IP and port shown in Wireless debugging or after tcpip:5555. " +
                    "The port often changes, so it stays editable. USB debugging must be authorised first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    modifier = Modifier.weight(2f),
                    value = host,
                    onValueChange = { host = it.trim() },
                    label = { Text("IP or host") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    modifier = Modifier.weight(1f),
                    value = port,
                    onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = { runWithLocalNetwork { viewModel.connectTcp(host, port) } },
                enabled = host.isNotBlank() && port.toIntOrNull() in 1..65535,
            ) {
                Text("Connect over Wi-Fi")
            }
            if (savedDevices.isNotEmpty()) {
                Text("Saved targets", style = MaterialTheme.typography.titleSmall)
                for (device in savedDevices) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                device.endpoint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = {
                            runWithLocalNetwork { viewModel.connectSavedDevice(device) }
                        }) {
                            Text("Connect")
                        }
                        TextButton(onClick = { viewModel.removeSavedDevice(device) }) {
                            Text("Forget")
                        }
                    }
                }
            }
            Text(
                "Port 5555 gives full control to any authorised host on the network. " +
                    "Use trusted networks only and disable wireless ADB when finished.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun PairingCard(
    lastHost: String,
    pairing: Boolean,
    viewModel: MainViewModel,
    runWithLocalNetwork: (() -> Unit) -> Unit,
) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(lastHost) {
        if (host.isBlank() && lastHost.isNotBlank()) host = lastHost
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Wireless debugging pairing (Android 11+ target)", style = MaterialTheme.typography.titleMedium)
            Text(
                "On the target, open Wireless debugging > Pair device with pairing code. Enter the IP, " +
                    "the pairing port (not the connect port), and the 6-digit code. After pairing, close " +
                    "that dialog and connect using the Wireless debugging port or Scan network.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    modifier = Modifier.weight(2f),
                    value = host,
                    onValueChange = { host = it.trim() },
                    label = { Text("IP or host") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    modifier = Modifier.weight(1f),
                    value = port,
                    onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Pair port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = code,
                onValueChange = { code = it.filter { ch -> ch.isDigit() }.take(6) },
                label = { Text("6-digit pairing code") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = !pairing && host.isNotBlank() &&
                    port.toIntOrNull() in 1..65535 && code.length == 6,
                onClick = { runWithLocalNetwork { viewModel.pairDevice(host, port, code) } },
            ) {
                Text(if (pairing) "Pairing..." else "Pair device")
            }
        }
    }
}

@Composable
private fun DiscoveryCard(
    discovery: MainViewModel.DiscoveryState,
    viewModel: MainViewModel,
    runWithLocalNetwork: (() -> Unit) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Hotspot and network discovery", style = MaterialTheme.typography.titleMedium)
            Text(
                "Controller IPv4: " +
                    if (discovery.localAddresses.isEmpty()) "none yet (connect Wi-Fi or hotspot)"
                    else discovery.localAddresses.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "To use the controller hotspot: turn on Hotspot in system settings, join the target " +
                    "to that hotspot, then scan. mDNS finds wireless-debugging ports; the scan checks port 5555.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !discovery.scanning,
                    onClick = { runWithLocalNetwork { viewModel.scanNetwork() } },
                ) {
                    Text(if (discovery.scanning) "Scanning..." else "Scan network")
                }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = { viewModel.openHotspotSettings() },
                ) {
                    Text("Hotspot settings")
                }
            }
            if (discovery.endpoints.isNotEmpty()) {
                for (endpoint in discovery.endpoints) {
                    DiscoveredRow(endpoint = endpoint) {
                        runWithLocalNetwork { viewModel.connectDiscovered(endpoint) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredRow(endpoint: DiscoveredEndpoint, onConnect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(endpoint.name, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${endpoint.endpoint}  (${endpoint.source})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onConnect) { Text("Connect") }
    }
}

@Composable
private fun SettingsCard(settings: MainViewModel.ControllerSettings, viewModel: MainViewModel) {
    var maxSizeText by remember(settings.maxSize) { mutableStateOf(settings.maxSize.toString()) }
    var bitrateText by remember(settings.bitrateMbps) { mutableStateOf(settings.bitrateMbps.toString()) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Video settings", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    modifier = Modifier.weight(1f),
                    value = maxSizeText,
                    onValueChange = { value ->
                        maxSizeText = value.filter { it.isDigit() }.take(4)
                        maxSizeText.toIntOrNull()?.let { viewModel.updateMaxSize(it) }
                    },
                    label = { Text("Max size (px)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    modifier = Modifier.weight(1f),
                    value = bitrateText,
                    onValueChange = { value ->
                        bitrateText = value.filter { it.isDigit() }.take(2)
                        bitrateText.toIntOrNull()?.let { viewModel.updateBitrateMbps(it) }
                    },
                    label = { Text("Bitrate (Mbps)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Stream audio", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Raw PCM playback. Requires Android 11+ on the target; older targets disable audio and keep video.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.audio,
                    onCheckedChange = { viewModel.updateAudioEnabled(it) },
                )
            }
            Text(
                "Defaults: 1280 px and 4 Mbps. Changes apply to new mirror sessions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusCard(connection: MainViewModel.ConnectionState, onDisconnect: () -> Unit) {
    val isError = connection is MainViewModel.ConnectionState.Error
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (connection) {
                MainViewModel.ConnectionState.Idle -> {
                    StatusTitle("No target connected")
                    StatusBody("Pick a device above and tap Connect. The target will ask you to Allow USB debugging.")
                }
                MainViewModel.ConnectionState.RequestingPermission -> {
                    StatusTitle("Waiting for USB permission")
                    StatusBody("Allow USB access to the target phone in the system prompt.")
                }
                MainViewModel.ConnectionState.Connecting -> {
                    StatusTitle("Connecting")
                    StatusBody("Opening the ADB connection...")
                }
                MainViewModel.ConnectionState.WaitingForAuthorization -> {
                    StatusTitle("Waiting for authorization")
                    StatusBody("Look at the target phone and tap Allow on the USB debugging prompt.")
                }
                is MainViewModel.ConnectionState.Connected -> {
                    StatusTitle("Connected")
                    Text(
                        "ro.product.model",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        connection.model ?: "(unknown)",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(onClick = onDisconnect) {
                        Text("Disconnect")
                    }
                }
                is MainViewModel.ConnectionState.Error -> {
                    StatusTitle("Error")
                    StatusBody(connection.message)
                    TextButton(onClick = onDisconnect) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun StatusBody(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}
