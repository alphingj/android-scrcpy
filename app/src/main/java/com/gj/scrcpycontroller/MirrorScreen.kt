package com.gj.scrcpycontroller

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gj.scrcpycontroller.input.InputMapper
import com.gj.scrcpycontroller.scrcpy.ControlMessages
import java.util.Locale

@Composable
fun MirrorScreen(viewModel: MainViewModel) {
    val mirrorState by viewModel.mirrorState.collectAsStateWithLifecycle()
    val connection by viewModel.connectionState.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val screenOff by viewModel.screenOff.collectAsStateWithLifecycle()
    val diagnosticsVisible by viewModel.diagnosticsVisible.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val connected = connection as? MainViewModel.ConnectionState.Connected
    var dialog by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var textInput by remember { mutableStateOf("") }
    var filePath by remember { mutableStateOf("/sdcard/Download/") }
    var pendingPullPath by remember { mutableStateOf<String?>(null) }
    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val path = pendingPullPath
        pendingPullPath = null
        if (uri != null && !path.isNullOrBlank()) {
            viewModel.pullFile(path, uri)
        }
    }
    val sendFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.sendFileToTarget(uri)
    }
    val installApkLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.installApkOnTarget(uri)
    }
    val context = LocalContext.current
    var pendingWirelessAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val localNetworkLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingWirelessAction
        pendingWirelessAction = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.showNotice("Local network permission is required to connect over Wi-Fi.")
        }
    }
    val enableWireless = {
        // Local network protection and its runtime permission only exist on
        // API 37 (Android 17) and newer.
        val granted = Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.enableWireless()
        } else {
            pendingWirelessAction = { viewModel.enableWireless() }
            localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        connected?.model ?: "Target",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        connected?.transportLabel ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { viewModel.disconnect() }) {
                    Text("Disconnect")
                }
            }

            notice?.let { message ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        message,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    TextButton(onClick = { viewModel.dismissNotice() }) { Text("OK") }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                when (val state = mirrorState) {
                    is MainViewModel.MirrorState.Streaming -> {
                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val aspect = state.width.toFloat() / state.height.toFloat()
                            val containerAspect = maxWidth.value / maxHeight.value
                            val width = if (containerAspect > aspect) maxHeight * aspect else maxWidth
                            val height = if (containerAspect > aspect) maxHeight else maxWidth / aspect
                            VideoSurface(
                                viewModel = viewModel,
                                videoWidth = state.width,
                                videoHeight = state.height,
                                modifier = Modifier.size(width, height),
                            )
                        }
                    }
                    MainViewModel.MirrorState.Starting, MainViewModel.MirrorState.Idle -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                "Starting scrcpy server on target...",
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    is MainViewModel.MirrorState.Error -> {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "Mirroring stopped",
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                state.message,
                                color = Color(0xFFFFB4AB),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { viewModel.retryMirroring() }) {
                                    Text("Retry")
                                }
                                TextButton(onClick = { viewModel.disconnect() }) {
                                    Text("Disconnect")
                                }
                            }
                        }
                    }
                }

                if (diagnosticsVisible && mirrorState is MainViewModel.MirrorState.Streaming) {
                    diagnostics?.let { d ->
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp),
                            shape = MaterialTheme.shapes.small,
                            color = Color.Black.copy(alpha = 0.72f),
                            contentColor = Color.White,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                DiagnosticLine("Transport", d.transport)
                                DiagnosticLine("Resolution", "${d.width}x${d.height}")
                                DiagnosticLine("FPS", String.format(Locale.US, "%.1f", d.fps))
                                DiagnosticLine(
                                    "Bitrate",
                                    String.format(Locale.US, "%.2f Mbps", d.bitrateMbps),
                                )
                                DiagnosticLine("Decoder", d.decoder ?: "unknown")
                                DiagnosticLine("Decoder queue", d.queueDepth.toString())
                                DiagnosticLine("Server SHA-256", d.serverSha256)
                                DiagnosticLine("Latency", "not measured (PTS is target clock)")
                            }
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier.navigationBarsPadding(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ControlButton("Back") { viewModel.sendKey(ControlMessages.KEYCODE_BACK) }
                    ControlButton("Home") { viewModel.sendKey(ControlMessages.KEYCODE_HOME) }
                    ControlButton("Recents") { viewModel.sendKey(ControlMessages.KEYCODE_APP_SWITCH) }
                    ControlButton("Power") { viewModel.sendKey(ControlMessages.KEYCODE_POWER) }
                    Box {
                        ControlButton("More") { menuOpen = true }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Volume down") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.sendKey(ControlMessages.KEYCODE_VOLUME_DOWN)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Volume up") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.sendKey(ControlMessages.KEYCODE_VOLUME_UP)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rotate") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.rotateDevice()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(if (screenOff) "Screen on" else "Screen off") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.toggleScreenOff()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Send text") },
                                onClick = {
                                    menuOpen = false
                                    dialog = "text"
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Backup file") },
                                onClick = {
                                    menuOpen = false
                                    dialog = "file"
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Send file") },
                                onClick = {
                                    menuOpen = false
                                    sendFileLauncher.launch(arrayOf("*/*"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Install APK") },
                                onClick = {
                                    menuOpen = false
                                    installApkLauncher.launch(arrayOf("*/*"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(if (diagnosticsVisible) "Hide diagnostics" else "Diagnostics") },
                                onClick = {
                                    menuOpen = false
                                    viewModel.toggleDiagnostics()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Use Wi-Fi") },
                                onClick = {
                                    menuOpen = false
                                    dialog = "enable_wireless"
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Disable Wi-Fi") },
                                onClick = {
                                    menuOpen = false
                                    dialog = "disable_wireless"
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    when (dialog) {
        "enable_wireless" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Enable wireless ADB (port 5555)") },
            text = {
                Text(
                    "This runs tcpip:5555 and reconnects over Wi-Fi so mirroring continues after " +
                        "the USB cable is removed. Port 5555 gives full control to any authorised " +
                        "host on the network. Only enable it on a trusted network.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    enableWireless()
                }) { Text("Enable") }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) { Text("Cancel") }
            },
        )
        "text" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Send text to target") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Focus a text field on the target first, then send text here. " +
                            "Long text is split into scrcpy text messages of at most 300 UTF-8 bytes.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        label = { Text("Text") },
                        singleLine = false,
                        maxLines = 4,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = textInput.isNotEmpty(),
                    onClick = {
                        val text = textInput
                        textInput = ""
                        dialog = null
                        viewModel.sendText(text)
                    },
                ) { Text("Send") }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) { Text("Cancel") }
            },
        )
        "file" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Backup a file from target") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Pulls one file from the target by path into a location you choose. " +
                            "Example: /sdcard/Download/photo.jpg",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = filePath,
                        onValueChange = { filePath = it },
                        label = { Text("File path on target") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = filePath.isNotBlank(),
                    onClick = {
                        val path = filePath.trim()
                        pendingPullPath = path
                        dialog = null
                        createDocumentLauncher.launch(path.substringAfterLast('/').ifBlank { "target-backup.bin" })
                    },
                ) { Text("Choose destination") }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) { Text("Cancel") }
            },
        )
        "disable_wireless" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Disable wireless ADB") },
            text = {
                Text(
                    "This sends the usb: service to stop adbd listening on port 5555 and " +
                        "disconnects the current session. Reconnect over USB or Wi-Fi when needed.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    viewModel.disableWireless()
                }) { Text("Disable") }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun DiagnosticLine(label: String, value: String) {
    Text(
        "$label: $value",
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        color = Color.White,
    )
}

@Composable
private fun ControlButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(label)
    }
}

@Composable
private fun VideoSurface(
    viewModel: MainViewModel,
    videoWidth: Int,
    videoHeight: Int,
    modifier: Modifier = Modifier,
) {
    val currentOnSurface by rememberUpdatedState<(android.view.Surface?) -> Unit> { viewModel.onSurfaceAvailable(it) }
    val latestVideoWidth = rememberUpdatedState(videoWidth)
    val latestVideoHeight = rememberUpdatedState(videoHeight)
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    Box(
        modifier = modifier
            .onSizeChanged { viewSize = it }
            .pointerInput(videoWidth, videoHeight, viewSize) {
                val width = viewSize.width
                val height = viewSize.height
                if (width <= 0 || height <= 0) return@pointerInput
                awaitEachGesture {
                    val active = mutableMapOf<Long, InputMapper.Point>()
                    val ignored = mutableSetOf<Long>()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (change in event.changes) {
                                val id = change.id.value
                                when {
                                    change.changedToDown() -> {
                                        val point = InputMapper.map(
                                            change.position.x,
                                            change.position.y,
                                            width,
                                            height,
                                            videoWidth,
                                            videoHeight,
                                        )
                                        if (point != null) {
                                            active[id] = point
                                            viewModel.onTouch(
                                                ControlMessages.ACTION_DOWN,
                                                id,
                                                point.x,
                                                point.y,
                                                1f,
                                                videoWidth,
                                                videoHeight,
                                            )
                                        } else {
                                            ignored += id
                                        }
                                        change.consume()
                                    }
                                    change.changedToUp() -> {
                                        val point = active.remove(id)
                                        if (point != null) {
                                            viewModel.onTouch(
                                                ControlMessages.ACTION_UP,
                                                id,
                                                point.x,
                                                point.y,
                                                0f,
                                                videoWidth,
                                                videoHeight,
                                            )
                                        } else {
                                            ignored.remove(id)
                                        }
                                        change.consume()
                                    }
                                    change.pressed && id in active -> {
                                        if (change.position != change.previousPosition) {
                                            val point = InputMapper.mapClamped(
                                                change.position.x,
                                                change.position.y,
                                                width,
                                                height,
                                                videoWidth,
                                                videoHeight,
                                            )
                                            if (point != null) {
                                                active[id] = point
                                                viewModel.onTouch(
                                                    ControlMessages.ACTION_MOVE,
                                                    id,
                                                    point.x,
                                                    point.y,
                                                    1f,
                                                    videoWidth,
                                                    videoHeight,
                                                )
                                            }
                                        }
                                        change.consume()
                                    }
                                }
                            }
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        // Use the newest video dimensions: after a rotation
                        // the server rejects events tagged with the old size.
                        val currentWidth = latestVideoWidth.value
                        val currentHeight = latestVideoHeight.value
                        for ((id, point) in active) {
                            viewModel.onTouch(
                                ControlMessages.ACTION_UP,
                                id,
                                point.x.coerceIn(0, (currentWidth - 1).coerceAtLeast(0)),
                                point.y.coerceIn(0, (currentHeight - 1).coerceAtLeast(0)),
                                0f,
                                currentWidth,
                                currentHeight,
                            )
                        }
                        active.clear()
                    }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            currentOnSurface(holder.surface)
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            currentOnSurface(null)
                        }
                    })
                }
            },
        )
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.onSurfaceAvailable(null) }
    }
}
