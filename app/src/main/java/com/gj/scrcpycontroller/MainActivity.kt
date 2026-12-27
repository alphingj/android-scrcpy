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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gj.scrcpycontroller.net.DiscoveredEndpoint
import com.gj.scrcpycontroller.net.SavedDevice
import com.gj.scrcpycontroller.ui.QrCodeEncoder
import com.gj.scrcpycontroller.ui.ScrcpyControllerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ScrcpyControllerTheme {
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
            viewModel.showNotice("Local network permission is required to pair and connect over Wi-Fi.")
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
    val qrPairing by viewModel.qrPairing.collectAsStateWithLifecycle()
    val runWithLocalNetwork = rememberLocalNetworkGate(viewModel)
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val tabs = listOf("USB", "Wi-Fi", "Pair", "Scan")

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_logo),
                    contentDescription = null,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp)),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Scrcpy Controller",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Control target phone over USB OTG or Wi-Fi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ConnectionBadge(connection)
            }

            notice?.let { message ->
                NoticeCard(message = message, onDismiss = { viewModel.dismissNotice() })
            }

            ConnectionStatusCard(
                connection = connection,
                onDisconnect = { viewModel.disconnect() },
            )

            PrimaryTabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title) },
                    )
                }
            }

            when (selectedTab) {
                0 -> UsbSection(devices = devices, viewModel = viewModel)
                1 -> WirelessCard(
                    savedDevices = savedDevices,
                    lastHost = lastHost,
                    lastPort = lastPort,
                    viewModel = viewModel,
                    runWithLocalNetwork = runWithLocalNetwork,
                )
                2 -> PairingCard(
                    lastHost = lastHost,
                    pairing = pairing,
                    qrPairing = qrPairing,
                    viewModel = viewModel,
                    runWithLocalNetwork = runWithLocalNetwork,
                    onScanNetwork = {
                        selectedTab = 3
                        runWithLocalNetwork { viewModel.scanNetwork() }
                    },
                )
                else -> DiscoveryCard(
                    discovery = discovery,
                    viewModel = viewModel,
                    runWithLocalNetwork = runWithLocalNetwork,
                )
            }

            SettingsCard(settings = settings, viewModel = viewModel)
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun ConnectionBadge(connection: MainViewModel.ConnectionState) {
    val (label, container, content) = when (connection) {
        MainViewModel.ConnectionState.Idle ->
            Triple("Idle", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
        MainViewModel.ConnectionState.RequestingPermission ->
            Triple("Permission", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        MainViewModel.ConnectionState.Connecting ->
            Triple("Connecting", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        MainViewModel.ConnectionState.WaitingForAuthorization ->
            Triple("Authorize", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        is MainViewModel.ConnectionState.Connected ->
            Triple("Connected", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        is MainViewModel.ConnectionState.Error ->
            Triple("Error", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = content,
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ConnectionStatusCard(
    connection: MainViewModel.ConnectionState,
    onDisconnect: () -> Unit,
) {
    val isError = connection is MainViewModel.ConnectionState.Error
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (connection) {
                MainViewModel.ConnectionState.Idle -> {
                    StatusTitle("No target connected")
                    StatusBody("Pick a connection method below. The target must ask you to allow debugging.")
                }
                MainViewModel.ConnectionState.RequestingPermission -> {
                    StatusTitle("Waiting for USB permission")
                    StatusBody("Allow USB access to the target phone in the system prompt.")
                }
                MainViewModel.ConnectionState.Connecting -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Column {
                            StatusTitle("Connecting")
                            StatusBody("Opening the ADB connection...")
                        }
                    }
                }
                MainViewModel.ConnectionState.WaitingForAuthorization -> {
                    StatusTitle("Waiting for authorization")
                    StatusBody("Look at the target phone and tap Allow on the USB debugging prompt.")
                }
                is MainViewModel.ConnectionState.Connected -> {
                    StatusTitle("Connected")
                    Text(
                        connection.model ?: "(unknown)",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TextButton(onClick = onDisconnect) { Text("Disconnect") }
                }
                is MainViewModel.ConnectionState.Error -> {
                    StatusTitle("Connection error")
                    StatusBody(connection.message)
                    TextButton(onClick = onDisconnect) { Text("Dismiss") }
                }
            }
        }
    }
}

@Composable
private fun UsbSection(devices: List<UsbDevice>, viewModel: MainViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("USB OTG", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Connect the target with an OTG cable. USB debugging must be on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { viewModel.refreshDevices() }) {
                Text("Refresh")
            }
        }

        if (devices.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("No ADB device found", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Check the OTG cable and that USB debugging is enabled, then tap Refresh.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            for (device in devices) {
                DeviceRow(device = device, onConnect = { viewModel.onConnectClicked(device) })
            }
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
            horizontalArrangement = Arrangement.spacedBy(12.dp),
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
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Connect over Wi-Fi", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Use the IP and port shown on the target's Wireless debugging screen. " +
                        "USB debugging must be authorised first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                HorizontalDivider()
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
                    "Use trusted networks only.",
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
    qrPairing: MainViewModel.QrPairingState,
    viewModel: MainViewModel,
    runWithLocalNetwork: (() -> Unit) -> Unit,
    onScanNetwork: () -> Unit,
) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(lastHost) {
        if (host.isBlank() && lastHost.isNotBlank()) host = lastHost
    }
    val qrBusy = qrPairing is MainViewModel.QrPairingState.Waiting ||
        qrPairing is MainViewModel.QrPairingState.Pairing
    // Keep the QR code visible while the target scans it.
    val view = LocalView.current
    DisposableEffect(qrBusy) {
        view.keepScreenOn = qrBusy
        onDispose { view.keepScreenOn = false }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Wireless debugging pairing", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Android 11+ target. Keep both phones on the same Wi-Fi network or hotspot.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text("Pair by QR code", style = MaterialTheme.typography.titleSmall)
            Text(
                "On the target, open Wireless debugging > Pair device with QR code, then point " +
                    "its camera at this code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (qrPairing) {
                MainViewModel.QrPairingState.Idle -> {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !pairing,
                        onClick = { runWithLocalNetwork { viewModel.startQrPairing() } },
                    ) {
                        Text("Show pairing QR code")
                    }
                }
                is MainViewModel.QrPairingState.Waiting -> {
                    QrPairingImage(payload = qrPairing.offer.payload)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "Waiting for the target to scan this code...",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = !pairing,
                            onClick = { runWithLocalNetwork { viewModel.startQrPairing() } },
                        ) {
                            Text("New code")
                        }
                        TextButton(onClick = { viewModel.cancelQrPairing() }) {
                            Text("Cancel")
                        }
                    }
                }
                is MainViewModel.QrPairingState.Pairing -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "Target found at ${qrPairing.host}:${qrPairing.port}. Pairing...",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(
                        modifier = Modifier.align(Alignment.End),
                        onClick = { viewModel.cancelQrPairing() },
                    ) {
                        Text("Cancel")
                    }
                }
                is MainViewModel.QrPairingState.Paired -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            qrPairing.message,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                viewModel.cancelQrPairing()
                                onScanNetwork()
                            },
                        ) {
                            Text("Scan network")
                        }
                        TextButton(onClick = { viewModel.cancelQrPairing() }) {
                            Text("Done")
                        }
                    }
                }
                is MainViewModel.QrPairingState.Failed -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            qrPairing.message,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            enabled = !pairing,
                            onClick = { runWithLocalNetwork { viewModel.startQrPairing() } },
                        ) {
                            Text("Show new QR code")
                        }
                        TextButton(onClick = { viewModel.cancelQrPairing() }) {
                            Text("Close")
                        }
                    }
                }
            }

            HorizontalDivider()

            Text("Pair with code instead", style = MaterialTheme.typography.titleSmall)
            Text(
                "On the target, open Pair device with pairing code. Enter its IP address, pairing " +
                    "port, and 6-digit code.",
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
                    enabled = !qrBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    modifier = Modifier.weight(1f),
                    value = port,
                    onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Pair port") },
                    singleLine = true,
                    enabled = !qrBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = code,
                onValueChange = { code = it.filter { ch -> ch.isDigit() }.take(6) },
                label = { Text("6-digit pairing code") },
                singleLine = true,
                enabled = !qrBusy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = !pairing && !qrBusy && host.isNotBlank() &&
                    port.toIntOrNull() in 1..65535 && code.length == 6,
                onClick = { runWithLocalNetwork { viewModel.pairDevice(host, port, code) } },
            ) {
                Text(if (pairing) "Pairing..." else "Pair with code")
            }
        }
    }
}

@Composable
private fun QrPairingImage(payload: String) {
    val bitmap = remember(payload) { QrCodeEncoder.encode(payload) }
    if (bitmap == null) {
        Text(
            "Could not render the QR code. Tap New code to try again.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        return
    }
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Pairing QR code. On the target, open Wireless debugging and tap Pair device with QR code.",
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .aspectRatio(1f)
                .background(Color.White, RoundedCornerShape(16.dp))
                .padding(12.dp),
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
        )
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
            Text("Find target on network", style = MaterialTheme.typography.titleMedium)
            Text(
                "Controller IPv4: " +
                    if (discovery.localAddresses.isEmpty()) "none yet (connect Wi-Fi or hotspot)"
                    else discovery.localAddresses.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Turn on the controller hotspot, join the target to it, then scan. " +
                    "mDNS finds wireless-debugging ports; the scan checks port 5555.",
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
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Video settings", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${settings.maxSize} px max size, ${settings.bitrateMbps} Mbps, " +
                            if (settings.audio) "audio on" else "audio off",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Hide" else "Edit")
                }
            }
            if (expanded) {
                HorizontalDivider()
                var maxSizeText by remember(settings.maxSize) { mutableStateOf(settings.maxSize.toString()) }
                var bitrateText by remember(settings.bitrateMbps) { mutableStateOf(settings.bitrateMbps.toString()) }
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
                            "Raw PCM playback. Requires Android 11+ on the target; older targets keep video only.",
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
}

@Composable
private fun StatusTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun StatusBody(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall)
}
