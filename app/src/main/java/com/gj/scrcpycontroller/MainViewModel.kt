package com.gj.scrcpycontroller

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Surface
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gj.scrcpy.adb.AdbConnection
import com.gj.scrcpy.adb.AdbConnectionState
import com.gj.scrcpy.adb.AdbException
import com.gj.scrcpy.adb.AdbKey
import com.gj.scrcpy.adb.AdbTransport
import com.gj.scrcpy.adb.DeviceInfo
import com.gj.scrcpy.adb.ShellQuote
import com.gj.scrcpycontroller.input.InputMapper
import com.gj.scrcpycontroller.net.AdbPairing
import com.gj.scrcpycontroller.net.DeviceStore
import com.gj.scrcpycontroller.net.DiscoveredEndpoint
import com.gj.scrcpycontroller.net.LanScanner
import com.gj.scrcpycontroller.net.LastUsbTarget
import com.gj.scrcpycontroller.net.MdnsDiscovery
import com.gj.scrcpycontroller.net.PostPairingDiscovery
import com.gj.scrcpycontroller.net.QrPairingDiscovery
import com.gj.scrcpycontroller.net.QrPairingOffer
import com.gj.scrcpycontroller.net.QrPairingOfferFactory
import com.gj.scrcpycontroller.net.ReconnectPolicy
import com.gj.scrcpycontroller.net.SavedDevice
import com.gj.scrcpycontroller.net.TcpTransport
import com.gj.scrcpycontroller.net.WirelessCommands
import com.gj.scrcpycontroller.scrcpy.AudioPlayer
import com.gj.scrcpycontroller.scrcpy.ClipboardSyncGuard
import com.gj.scrcpycontroller.scrcpy.ControlMessages
import com.gj.scrcpycontroller.scrcpy.Diagnostics
import com.gj.scrcpycontroller.scrcpy.DiagnosticsMath
import com.gj.scrcpycontroller.scrcpy.ScrcpyProtocol
import com.gj.scrcpycontroller.scrcpy.ScrcpyConfig
import com.gj.scrcpycontroller.scrcpy.ScrcpySession
import com.gj.scrcpycontroller.scrcpy.VideoDecoder
import com.gj.scrcpycontroller.security.AdbKeyStore
import com.gj.scrcpycontroller.usb.UsbAdb
import com.gj.scrcpycontroller.usb.UsbAdbTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val usbManager = application.getSystemService(Context.USB_SERVICE) as UsbManager
    private val keyStore = AdbKeyStore(application)
    private val deviceStore = DeviceStore(application)
    private val clipboardManager = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val clipboardGuard = ClipboardSyncGuard()
    private val clipboardSequence = AtomicLong(0)
    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        onLocalClipboardChanged()
    }

    private val _devices = MutableStateFlow<List<UsbDevice>>(emptyList())
    val devices: StateFlow<List<UsbDevice>> = _devices.asStateFlow()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _mirrorState = MutableStateFlow<MirrorState>(MirrorState.Idle)
    val mirrorState: StateFlow<MirrorState> = _mirrorState.asStateFlow()

    private val _settings = MutableStateFlow(ControllerSettings())
    val settings: StateFlow<ControllerSettings> = _settings.asStateFlow()

    private val _savedDevices = MutableStateFlow<List<SavedDevice>>(emptyList())
    val savedDevices: StateFlow<List<SavedDevice>> = _savedDevices.asStateFlow()

    private val _lastHost = MutableStateFlow("")
    val lastHost: StateFlow<String> = _lastHost.asStateFlow()

    private val _lastPort = MutableStateFlow("5555")
    val lastPort: StateFlow<String> = _lastPort.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _discovery = MutableStateFlow(DiscoveryState())
    val discovery: StateFlow<DiscoveryState> = _discovery.asStateFlow()

    private val _screenOff = MutableStateFlow(false)
    val screenOff: StateFlow<Boolean> = _screenOff.asStateFlow()

    private val _pairing = MutableStateFlow(false)
    val pairing: StateFlow<Boolean> = _pairing.asStateFlow()

    private val _qrPairing = MutableStateFlow<QrPairingState>(QrPairingState.Idle)
    val qrPairing: StateFlow<QrPairingState> = _qrPairing.asStateFlow()

    private val _diagnosticsVisible = MutableStateFlow(false)
    val diagnosticsVisible: StateFlow<Boolean> = _diagnosticsVisible.asStateFlow()

    private val _diagnostics = MutableStateFlow<Diagnostics?>(null)
    val diagnostics: StateFlow<Diagnostics?> = _diagnostics.asStateFlow()

    private val sessionLock = Any()
    private val connectionGeneration = AtomicLong(0)

    @Volatile
    private var connection: AdbConnection? = null
    private var connectionScope: CoroutineScope? = null
    private var connectionJob: Job? = null
    private var stateJob: Job? = null

    @Volatile
    private var session: ScrcpySession? = null
    private var sessionJob: Job? = null
    private var controlQueue: ControlQueue? = null
    private var controlJob: Job? = null

    @Volatile
    private var decoder: VideoDecoder? = null

    @Volatile
    private var audioPlayer: AudioPlayer? = null

    private var pendingDevice: UsbDevice? = null

    @Volatile
    private var intentionalClose = false

    @Volatile
    private var serverBytes: ByteArray? = null
    private var currentHost: String? = null
    private var currentPort: Int? = null
    private var lastUsbTarget: LastUsbTarget? = null
    private var reconnectJob: Job? = null
    private var diagnosticsJob: Job? = null
    private var mdnsDiscovery: MdnsDiscovery? = null
    private var discoveryJob: Job? = null

    private var qrDiscovery: QrPairingDiscovery? = null
    private var qrTimeoutJob: Job? = null
    private var qrPairJob: Job? = null
    private var postPairingDiscovery: PostPairingDiscovery? = null
    private var postPairingTimeoutJob: Job? = null
    private var qrGeneration = 0L

    @Volatile
    private var currentSurface: Surface? = null

    private fun primaryClipText(): String? {
        val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        val text = runCatching {
            clip.getItemAt(0).coerceToText(getApplication()).toString()
        }.getOrNull()
        return text?.takeIf { it.isNotEmpty() }
    }

    private fun onLocalClipboardChanged() {
        val text = primaryClipText() ?: return
        if (!clipboardGuard.shouldSendLocal(text)) return
        if (_connectionState.value !is ConnectionState.Connected) return
        if (_mirrorState.value !is MirrorState.Streaming) return
        val sequence = clipboardSequence.incrementAndGet()
        enqueueControl(ControlMessages.setClipboard(sequence, text, paste = false))
    }

    private fun applyTargetClipboard(text: String) {
        if (text.isEmpty()) return
        if (primaryClipText() == text) return
        clipboardGuard.onTargetApplied(text)
        runCatching {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("scrcpy", text))
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = pendingDevice ?: IntentCompat.getParcelableExtra(
                        intent,
                        UsbManager.EXTRA_DEVICE,
                        UsbDevice::class.java,
                    )
                    pendingDevice = null
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted && device != null) {
                        startUsbConnection(device)
                    } else {
                        _connectionState.value = ConnectionState.Error(
                            "USB permission denied. Allow access to the target phone to continue.",
                        )
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    refreshDevices()
                    val device = IntentCompat.getParcelableExtra(
                        intent,
                        UsbManager.EXTRA_DEVICE,
                        UsbDevice::class.java,
                    )
                    reconnectUsbOnAttach(device)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> refreshDevices()
            }
        }
    }

    init {
        refreshDevices()
        viewModelScope.launch {
            deviceStore.devices.collect { _savedDevices.value = it }
        }
        viewModelScope.launch {
            deviceStore.lastEndpoint.collect { endpoint ->
                if (endpoint != null) {
                    _lastHost.value = endpoint.host
                    _lastPort.value = endpoint.port.toString()
                }
            }
        }
        viewModelScope.launch {
            deviceStore.lastUsbTarget.collect { lastUsbTarget = it }
        }
        viewModelScope.launch {
            val addresses = LanScanner.localIpv4Addresses()
            _discovery.value = _discovery.value.copy(localAddresses = addresses)
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            application,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        runCatching { clipboardManager.addPrimaryClipChangedListener(primaryClipListener) }
    }

    fun refreshDevices() {
        val list = usbManager.deviceList.values
            .filter { UsbAdb.isAdbDevice(it) }
            .sortedBy { it.deviceName }
        _devices.value = list
    }

    fun onConnectClicked(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            startUsbConnection(device)
            return
        }
        pendingDevice = device
        _connectionState.value = ConnectionState.RequestingPermission
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(getApplication<Application>().packageName)
        val pendingIntent = PendingIntent.getBroadcast(
            getApplication(),
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        usbManager.requestPermission(device, pendingIntent)
    }

    fun updateMaxSize(value: Int) {
        _settings.value = _settings.value.copy(maxSize = value.coerceIn(320, 4096))
    }

    fun updateBitrateMbps(value: Int) {
        _settings.value = _settings.value.copy(bitrateMbps = value.coerceIn(1, 50))
    }

    fun updateAudioEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(audio = enabled)
    }

    fun connectTcp(hostInput: String, portInput: String) {
        val host = hostInput.trim().removePrefix("[").removeSuffix("]")
        val port = portInput.trim().toIntOrNull()
        if (host.isBlank()) {
            _notice.value = "Enter the target IP address or hostname."
            return
        }
        if (port == null || port !in 1..65535) {
            _notice.value = "Port must be between 1 and 65535."
            return
        }
        connectTcpInternal(host, port, null)
    }

    fun connectSavedDevice(device: SavedDevice) {
        connectTcpInternal(device.host, device.port, device.name)
    }

    fun removeSavedDevice(device: SavedDevice) {
        viewModelScope.launch { deviceStore.remove(device.host, device.port) }
    }

    fun pairDevice(hostInput: String, portInput: String, codeInput: String) {
        if (_pairing.value) return
        if (qrBusy()) {
            _notice.value = "Cancel the QR pairing attempt before pairing with a code."
            return
        }
        val host = hostInput.trim().removePrefix("[").removeSuffix("]")
        if (host.isBlank()) {
            _notice.value = "Enter the target IP address or hostname."
            return
        }
        _notice.value = null
        _pairing.value = true
        viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { keyStore.getOrCreateKey() }
                val message = AdbPairing.pair(host, portInput, codeInput, key)
                _lastHost.value = host
                _notice.value = message
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _notice.value = "Pairing failed: ${errorMessage(t)}"
            } finally {
                _pairing.value = false
            }
        }
    }

    fun startQrPairing() {
        if (_pairing.value) {
            _notice.value = "Finish the current pairing attempt first."
            return
        }
        stopQrPairingWork()
        val generation = ++qrGeneration
        val offer = QrPairingOfferFactory.create()
        _notice.value = null
        _qrPairing.value = QrPairingState.Waiting(offer)
        val discovery = QrPairingDiscovery(
            context = getApplication(),
            expectedServiceName = offer.serviceName,
            onFound = { endpoint -> onQrTargetFound(generation, offer, endpoint) },
            onError = { message -> onQrDiscoveryError(generation, message) },
        )
        qrDiscovery = discovery
        discovery.start()
        qrTimeoutJob = viewModelScope.launch {
            delay(QR_PAIRING_TIMEOUT_MS)
            if (generation == qrGeneration && _qrPairing.value is QrPairingState.Waiting) {
                qrDiscovery?.stop()
                qrDiscovery = null
                qrTimeoutJob = null
                _qrPairing.value = QrPairingState.Failed(
                    "No target joined within 2 minutes. Show a new QR code and scan it again.",
                )
            }
        }
    }

    fun cancelQrPairing() {
        qrGeneration++
        stopQrPairingWork()
        diagnosticsJob?.cancel()
        diagnosticsJob = null
        _qrPairing.value = QrPairingState.Idle
    }

    private fun qrBusy(): Boolean {
        val state = _qrPairing.value
        return state is QrPairingState.Waiting || state is QrPairingState.Pairing
    }

    private fun stopQrPairingWork() {
        qrDiscovery?.stop()
        qrDiscovery = null
        qrTimeoutJob?.cancel()
        qrTimeoutJob = null
        qrPairJob?.cancel()
        qrPairJob = null
        postPairingDiscovery?.stop()
        postPairingDiscovery = null
        postPairingTimeoutJob?.cancel()
        postPairingTimeoutJob = null
    }

    private fun startPostPairingConnect(generation: Long, host: String) {
        postPairingDiscovery?.stop()
        postPairingTimeoutJob?.cancel()
        val discovery = PostPairingDiscovery(
            context = getApplication(),
            pairedHost = host,
            onFound = { endpoint ->
                val state = _connectionState.value
                val active = state is ConnectionState.Connecting ||
                    state is ConnectionState.WaitingForAuthorization ||
                    state is ConnectionState.Connected
                if (generation == qrGeneration && !active) {
                    postPairingDiscovery?.stop()
                    postPairingDiscovery = null
                    postPairingTimeoutJob?.cancel()
                    postPairingTimeoutJob = null
                    connectTcpInternal(endpoint.host, endpoint.port, endpoint.name)
                }
            },
        )
        postPairingDiscovery = discovery
        discovery.start()
        postPairingTimeoutJob = viewModelScope.launch {
            delay(POST_PAIRING_CONNECT_TIMEOUT_MS)
            if (generation == qrGeneration) {
                postPairingDiscovery?.stop()
                postPairingDiscovery = null
            }
            postPairingTimeoutJob = null
        }
    }

    private fun onQrTargetFound(
        generation: Long,
        offer: QrPairingOffer,
        endpoint: DiscoveredEndpoint,
    ) {
        if (generation != qrGeneration || _qrPairing.value !is QrPairingState.Waiting) return
        qrDiscovery?.stop()
        qrDiscovery = null
        qrTimeoutJob?.cancel()
        qrTimeoutJob = null
        _qrPairing.value = QrPairingState.Pairing(offer, endpoint.host, endpoint.port)
        qrPairJob = viewModelScope.launch {
            try {
                val key = withContext(Dispatchers.IO) { keyStore.getOrCreateKey() }
                if (generation != qrGeneration) return@launch
                val message = AdbPairing.pairWithQrCode(
                    hostInput = endpoint.host,
                    port = endpoint.port,
                    password = offer.password,
                    key = key,
                )
                if (generation != qrGeneration) return@launch
                _lastHost.value = endpoint.host
                _qrPairing.value = QrPairingState.Paired(
                    host = endpoint.host,
                    port = endpoint.port,
                    message = message,
                )
                startPostPairingConnect(generation, endpoint.host)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (generation == qrGeneration) {
                    _qrPairing.value = QrPairingState.Failed(
                        "Pairing failed: ${errorMessage(t)}",
                    )
                }
            }
        }
    }

    private fun onQrDiscoveryError(generation: Long, message: String) {
        if (generation != qrGeneration || _qrPairing.value !is QrPairingState.Waiting) return
        qrDiscovery?.stop()
        qrDiscovery = null
        qrTimeoutJob?.cancel()
        qrTimeoutJob = null
        _qrPairing.value = QrPairingState.Failed(message)
    }

    fun dismissNotice() {
        _notice.value = null
    }

    fun showNotice(message: String) {
        _notice.value = message
    }

    fun connectDiscovered(endpoint: DiscoveredEndpoint) {
        connectTcpInternal(endpoint.host, endpoint.port, endpoint.name)
    }

    fun scanNetwork() {
        mdnsDiscovery?.stop()
        discoveryJob?.cancel()
        _notice.value = null
        _discovery.value = _discovery.value.copy(scanning = true, endpoints = emptyList())
        val discovery = MdnsDiscovery(getApplication()) { endpoint -> addDiscovered(endpoint) }
        mdnsDiscovery = discovery
        discovery.start()
        discoveryJob = viewModelScope.launch {
            try {
                val local = LanScanner.localIpv4Addresses()
                _discovery.value = _discovery.value.copy(localAddresses = local)
                val scan = async { LanScanner.scan(port = 5555) }
                delay(4_000)
                val found = scan.await()
                found.forEach { addDiscovered(it) }
                if (_discovery.value.endpoints.isEmpty()) {
                    _notice.value = "No target found. Check Wi-Fi or hotspot, or enter the IP and port manually."
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                _notice.value = "Network scan failed: ${errorMessage(t)}"
            } finally {
                discovery.stop()
                if (mdnsDiscovery === discovery) mdnsDiscovery = null
                _discovery.value = _discovery.value.copy(scanning = false)
            }
        }
    }

    private fun addDiscovered(endpoint: DiscoveredEndpoint) {
        val current = _discovery.value
        val existing = current.endpoints.firstOrNull {
            it.host == endpoint.host && it.port == endpoint.port
        }
        if (existing != null && existing.source == "mDNS" && endpoint.source != "mDNS") return
        val merged = current.endpoints
            .filterNot { it.host == endpoint.host && it.port == endpoint.port } + endpoint
        _discovery.value = current.copy(
            endpoints = merged.sortedWith(compareBy({ it.source != "mDNS" }, { it.name.lowercase() })),
        )
    }

    fun openHotspotSettings() {
        val context = getApplication<Application>()
        val candidates = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent("android.settings.WIFI_TETHERING_SETTINGS"),
            Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS),
        )
        for (intent in candidates) {
            val launched = runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (launched) return
        }
        showNotice("Open system settings > Hotspot & tethering to enable the controller hotspot.")
    }

    /**
     * Runs `tcpip:5555` over the current ADB connection and reconnects to the
     * target's Wi-Fi address so mirroring continues without the USB cable.
     */
    fun enableWireless() {
        val conn = connection ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        _notice.value = null
        viewModelScope.launch {
            val targetIp = runCatching {
                withContext(Dispatchers.IO) { findTargetIp(conn) }
            }.getOrNull()
            if (targetIp == null) {
                if (_connectionState.value is ConnectionState.Connected) {
                    _notice.value = "Could not find the target's Wi-Fi IP address. Connect the target to Wi-Fi and retry."
                }
                return@launch
            }
            intentionalClose = true
            val switchResult = runCatching {
                withContext(Dispatchers.IO) {
                    val stream = conn.openStream("tcpip:5555")
                    try {
                        withTimeoutOrNull(4_000) { stream.readAll() }
                    } finally {
                        runCatching { stream.close() }
                    }
                }
            }
            if (switchResult.isFailure) {
                intentionalClose = false
                _notice.value = "Could not enable wireless ADB: ${errorMessage(switchResult.exceptionOrNull()!!)}"
                return@launch
            }
            delay(1_000)
            connectTcpInternal(targetIp, 5555, null)
            _notice.value = "Wireless ADB enabled. Reconnecting to $targetIp:5555 without the cable."
        }
    }

    /** Sends the `usb:` service to turn off wireless ADB (port 5555). */
    fun disableWireless() {
        val conn = connection
        if (_connectionState.value !is ConnectionState.Connected || conn == null) return
        _notice.value = null
        viewModelScope.launch {
            intentionalClose = true
            runCatching {
                withContext(Dispatchers.IO) {
                    val stream = conn.openStream("usb:")
                    try {
                        withTimeoutOrNull(3_000) { stream.readAll() }
                    } finally {
                        runCatching { stream.close() }
                    }
                }
            }
            disconnect()
            _notice.value = "Wireless ADB disabled (usb: service sent). Reconnect over USB or Wi-Fi when needed."
        }
    }

    private suspend fun findTargetIp(conn: AdbConnection): String? {
        val output = runCatching {
            conn.shell(
                "(ip -4 route 2>/dev/null; ip -4 addr show wlan0 2>/dev/null; " +
                    "getprop dhcp.wlan0.ipaddress 2>/dev/null)",
            )
        }.getOrNull().orEmpty()
        return WirelessCommands.parseTargetIpv4(output)
    }

    private fun connectTcpInternal(
        host: String,
        port: Int,
        savedName: String?,
        isReconnect: Boolean = false,
    ) {
        if (!isReconnect) cancelReconnect()
        val label = savedName?.takeIf { it.isNotBlank() } ?: "$host:$port"
        connect(
            transportLabel = "Wi-Fi $host:$port",
            tcpHost = host,
            tcpPort = port,
            openTransport = { key -> TcpTransport.connect(host, port, key) },
        )
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
    }

    /** Retries a dropped TCP connection at the same endpoint with bounded backoff. */
    private fun scheduleReconnect(host: String, port: Int) {
        cancelReconnect()
        reconnectJob = viewModelScope.launch {
            for (attempt in 1..ReconnectPolicy.maxAttempts) {
                val delayMs = ReconnectPolicy.delayBefore(attempt) ?: break
                delay(delayMs)
                if (!reconnectStillValid(host, port)) return@launch
                connectTcpInternal(host, port, null, isReconnect = true)
                val outcome = withTimeoutOrNull(RECONNECT_ATTEMPT_TIMEOUT_MS) {
                    _connectionState.first {
                        it is ConnectionState.Connected ||
                            it is ConnectionState.Error ||
                            it is ConnectionState.Idle ||
                            it is ConnectionState.WaitingForAuthorization ||
                            it is ConnectionState.RequestingPermission
                    }
                }
                when (outcome) {
                    is ConnectionState.Error -> Unit
                    else -> return@launch
                }
            }
        }
    }

    private fun reconnectStillValid(host: String, port: Int): Boolean {
        if (intentionalClose) return false
        val state = _connectionState.value
        if (state !is ConnectionState.Error) return false
        return currentHost == host && currentPort == port
    }

    private fun reconnectUsbOnAttach(device: UsbDevice?) {
        if (device == null || !UsbAdb.isAdbDevice(device)) return
        val target = lastUsbTarget ?: return
        if (device.vendorId != target.vendorId || device.productId != target.productId) return
        if (!usbManager.hasPermission(device)) return
        val state = _connectionState.value
        val busy = state is ConnectionState.Connected ||
            state is ConnectionState.Connecting ||
            state is ConnectionState.WaitingForAuthorization ||
            state is ConnectionState.RequestingPermission
        if (busy) return
        startUsbConnection(device)
    }

    fun onSurfaceAvailable(surface: Surface?) {
        synchronized(sessionLock) {
            currentSurface = surface
            decoder?.setSurface(surface)
        }
    }

    fun sendKey(keycode: Int) {
        enqueueControl(ControlMessages.injectKeycode(ControlMessages.ACTION_DOWN, keycode))
        enqueueControl(ControlMessages.injectKeycode(ControlMessages.ACTION_UP, keycode))
    }

    fun rotateDevice() {
        enqueueControl(ControlMessages.rotateDevice())
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        val active = session ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { active.sendText(text) }
            } catch (c: CancellationException) {
                throw c
            } catch (error: Throwable) {
                if (session === active) {
                    showNotice("Text input failed: ${errorMessage(error)}")
                }
            }
        }
    }

    /** Turns the target display off while mirroring continues; toggles back on. */
    fun toggleScreenOff() {
        if (session == null || _mirrorState.value !is MirrorState.Streaming) return
        val newValue = !_screenOff.value
        if (newValue) {
            enqueueControl(ControlMessages.setDisplayPower(false))
        } else {
            enqueueControl(ControlMessages.setDisplayPower(true))
        }
        _screenOff.value = newValue
    }

    fun toggleDiagnostics() {
        val visible = !_diagnosticsVisible.value
        _diagnosticsVisible.value = visible
        diagnosticsJob?.cancel()
        diagnosticsJob = null
        if (!visible) {
            _diagnostics.value = null
            return
        }
        diagnosticsJob = viewModelScope.launch {
            var lastSession: ScrcpySession? = null
            var lastBytes = 0L
            var lastFrames = 0L
            var lastAt = SystemClock.elapsedRealtime()
            while (true) {
                delay(1_000)
                val active = session
                val state = _connectionState.value
                val mirror = _mirrorState.value
                if (active == null || state !is ConnectionState.Connected || mirror !is MirrorState.Streaming) {
                    _diagnostics.value = null
                    lastSession = null
                    continue
                }
                if (active !== lastSession) {
                    lastSession = active
                    val stats = active.videoStats()
                    lastBytes = stats.bytes
                    lastFrames = stats.frames
                    lastAt = SystemClock.elapsedRealtime()
                    continue
                }
                val stats = active.videoStats()
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastAt
                val fps = DiagnosticsMath.fps(stats.frames - lastFrames, elapsed)
                val mbps = DiagnosticsMath.bitrateMbps(stats.bytes - lastBytes, elapsed)
                lastBytes = stats.bytes
                lastFrames = stats.frames
                lastAt = now
                val activeDecoder = decoder
                _diagnostics.value = Diagnostics(
                    width = mirror.width,
                    height = mirror.height,
                    fps = fps,
                    bitrateMbps = mbps,
                    decoder = activeDecoder?.codecName,
                    queueDepth = activeDecoder?.queueDepth ?: 0,
                    transport = state.transportLabel,
                    serverSha256 = ScrcpyProtocol.SERVER_SHA256,
                )
            }
        }
    }

    /** Pulls one file from the target into the document URI selected by the user. */
    fun pullFile(remotePathInput: String, destination: Uri) {
        val path = remotePathInput.trim()
        if (path.isEmpty()) {
            showNotice("Enter the file path on the target.")
            return
        }
        val conn = connection
        if (conn == null || _connectionState.value !is ConnectionState.Connected) {
            showNotice("Connect to the target before backing up a file.")
            return
        }
        showNotice("Backing up $path ...")
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val output = resolver.openOutputStream(destination)
                        ?: throw AdbException("Could not open the destination file.")
                    output.use { out ->
                        conn.pull(path) { chunk -> out.write(chunk) }
                    }
                }
            }
            val message = result.fold(
                onSuccess = { bytes -> "Backup complete: $path ($bytes bytes)" },
                onFailure = { error -> "Backup failed: ${errorMessage(error)}" },
            )
            _notice.value = message
        }
    }


    private fun remoteFileName(uri: Uri, fallback: String): String {
        val resolver = getApplication<Application>().contentResolver
        val queried = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        }.getOrNull()
        val raw = queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment
        val base = raw?.substringAfterLast('/')?.substringAfterLast('\\')
        val safe = base?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.trim('.')?.take(100)
        return safe?.takeIf { it.isNotBlank() } ?: fallback
    }

    /** Streams one file picked by the user into /sdcard/Download on the target. */
    fun sendFileToTarget(uri: Uri) {
        val conn = connection
        if (conn == null || _connectionState.value !is ConnectionState.Connected) {
            showNotice("Connect to the target before sending a file.")
            return
        }
        val name = remoteFileName(uri, "file-${System.currentTimeMillis()}.bin")
        val remotePath = "/sdcard/Download/$name"
        showNotice("Sending $name ...")
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val input = resolver.openInputStream(uri)
                        ?: throw AdbException("Could not open the selected file.")
                    input.use { stream ->
                        var lastNotice = 0L
                        conn.pushStream(remotePath, stream) { bytes ->
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastNotice >= NOTICE_THROTTLE_MS) {
                                lastNotice = now
                                val mb = bytes / (1024.0 * 1024.0)
                                _notice.value = String.format(Locale.US, "Sending %s: %.2f MB", name, mb)
                            }
                        }
                    }
                }
            }
            result.fold(
                onSuccess = { bytes -> _notice.value = "Sent $name to Download ($bytes bytes)" },
                onFailure = { error -> _notice.value = "Send failed: ${errorMessage(error)}" },
            )
        }
    }

    /** Uploads an APK to /data/local/tmp and installs it with pm install -r. */
    fun installApkOnTarget(uri: Uri) {
        val conn = connection
        if (conn == null || _connectionState.value !is ConnectionState.Connected) {
            showNotice("Connect to the target before installing an APK.")
            return
        }
        val name = remoteFileName(uri, "app.apk")
        val remotePath = "/data/local/tmp/${name.removeSuffix(".apk")}-${System.currentTimeMillis()}.apk"
        showNotice("Uploading $name ...")
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val input = resolver.openInputStream(uri)
                        ?: throw AdbException("Could not open the selected APK.")
                    input.use { stream ->
                        var lastNotice = 0L
                        conn.pushStream(remotePath, stream) { bytes ->
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastNotice >= NOTICE_THROTTLE_MS) {
                                lastNotice = now
                                val mb = bytes / (1024.0 * 1024.0)
                                _notice.value = String.format(Locale.US, "Uploading %s: %.2f MB", name, mb)
                            }
                        }
                    }
                    _notice.value = "Installing $name ..."
                    val output = try {
                        conn.shell("pm install -r ${ShellQuote.quote(remotePath)}")
                    } finally {
                        runCatching { conn.shell("rm -f ${ShellQuote.quote(remotePath)}") }
                    }
                    val trimmed = output.trim()
                    if (!trimmed.contains("Success")) {
                        val detail = trimmed.lineSequence().lastOrNull { it.isNotBlank() } ?: "no output"
                        throw AdbException("Install failed: $detail")
                    }
                    trimmed
                }
            }
            result.fold(
                onSuccess = { _notice.value = "Installed $name on target" },
                onFailure = { error -> _notice.value = "Install failed: ${errorMessage(error)}" },
            )
        }
    }

    fun onTouch(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        pressure: Float,
        screenWidth: Int,
        screenHeight: Int,
    ) {
        if (_mirrorState.value !is MirrorState.Streaming) return
        enqueueControl(
            ControlMessages.injectTouch(
                action = action,
                pointerId = pointerId,
                x = x,
                y = y,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                pressure = pressure,
            ),
        )
    }

    private fun enqueueControl(message: ByteArray) {
        val queue = synchronized(sessionLock) { controlQueue } ?: return
        queue.offer(message)
    }

    private fun enqueueControlFor(expected: ScrcpySession?, message: ByteArray) {
        if (expected == null) return
        val queue = synchronized(sessionLock) {
            if (session === expected) controlQueue else null
        } ?: return
        queue.offer(message)
    }

    fun retryMirroring() {
        val conn: AdbConnection
        val scope: CoroutineScope
        val generation: Long
        synchronized(sessionLock) {
            if (_connectionState.value !is ConnectionState.Connected) return
            conn = connection ?: return
            scope = connectionScope ?: return
            generation = connectionGeneration.get()
        }
        startSession(conn, scope, generation)
    }

    fun disconnect() {
        cancelReconnect()
        val stopJob: Job?
        val oldConnection: AdbConnection?
        val oldScope: CoroutineScope?
        synchronized(sessionLock) {
            intentionalClose = true
            connectionGeneration.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
            stateJob?.cancel()
            stateJob = null
            stopJob = stopCurrentSession()
            oldConnection = connection
            oldScope = connectionScope
            connection = null
            connectionScope = null
            currentSurface = null
            currentHost = null
            currentPort = null
            _screenOff.value = false
            _mirrorState.value = MirrorState.Idle
            _connectionState.value = ConnectionState.Idle
        }
        closeConnectionAsync(oldConnection, oldScope, stopJob)
    }

    private fun startUsbConnection(device: UsbDevice) {
        cancelReconnect()
        viewModelScope.launch {
            deviceStore.saveLastUsbTarget(device.vendorId, device.productId)
        }
        val label = listOfNotNull(device.manufacturerName, device.productName)
            .joinToString(" ")
            .ifBlank { "USB device" }
        connect(
            transportLabel = label,
            tcpHost = null,
            tcpPort = null,
            openTransport = { _ -> UsbAdb.open(usbManager, device) },
        )
    }

    private fun connect(
        transportLabel: String,
        tcpHost: String?,
        tcpPort: Int?,
        openTransport: suspend (AdbKey) -> AdbTransport,
    ) {
        val generation: Long
        val stopJob: Job?
        val oldConnection: AdbConnection?
        val oldScope: CoroutineScope?
        synchronized(sessionLock) {
            intentionalClose = false
            generation = connectionGeneration.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
            stateJob?.cancel()
            stateJob = null
            stopJob = stopCurrentSession()
            oldConnection = connection
            oldScope = connectionScope
            connection = null
            connectionScope = null
            _mirrorState.value = MirrorState.Idle
            _notice.value = null
            _connectionState.value = ConnectionState.Connecting
        }
        closeConnectionAsync(oldConnection, oldScope, stopJob)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val job = viewModelScope.launch {
            var created: AdbConnection? = null
            var createdStateJob: Job? = null
            var keepConnection = false
            try {
                val key = withContext(Dispatchers.IO) { keyStore.getOrCreateKey() }
                if (connectionGeneration.get() != generation) return@launch
                val transport = withContext(Dispatchers.IO) { openTransport(key) }
                if (connectionGeneration.get() != generation) {
                    runCatching { transport.close() }
                    scope.cancel()
                    return@launch
                }
                val conn = AdbConnection(transport, key, scope)
                created = conn
                synchronized(sessionLock) {
                    if (connectionGeneration.get() == generation) {
                        connection = conn
                        connectionScope = scope
                    }
                }
                if (connection !== conn) {
                    runCatching { conn.close() }
                    scope.cancel()
                    return@launch
                }
                val collector = viewModelScope.launch {
                    conn.state.collectLatest { state ->
                        if (connectionGeneration.get() != generation) return@collectLatest
                        when (state) {
                            AdbConnectionState.WaitingForAuthorization -> {
                                if (_connectionState.value is ConnectionState.Connecting ||
                                    _connectionState.value is ConnectionState.RequestingPermission
                                ) {
                                    _connectionState.value = ConnectionState.WaitingForAuthorization
                                }
                            }
                            AdbConnectionState.Disconnected -> {
                                if (!intentionalClose && _connectionState.value is ConnectionState.Connected) {
                                    stopCurrentSession(conn, generation)
                                    var retryHost: String? = null
                                    var retryPort: Int? = null
                                    synchronized(sessionLock) {
                                        if (connectionGeneration.get() == generation && !intentionalClose) {
                                            _mirrorState.value = MirrorState.Idle
                                            _connectionState.value = ConnectionState.Error(
                                                "Target disconnected. Reconnecting...",
                                            )
                                            retryHost = currentHost
                                            retryPort = currentPort
                                        }
                                    }
                                    val host = retryHost
                                    val port = retryPort
                                    if (host != null && port != null) {
                                        scheduleReconnect(host, port)
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                createdStateJob = collector
                val collectorInstalled = synchronized(sessionLock) {
                    if (connectionGeneration.get() == generation && connection === conn) {
                        stateJob = collector
                        true
                    } else {
                        false
                    }
                }
                if (!collectorInstalled) {
                    collector.cancel()
                    return@launch
                }

                val info = conn.connect()
                if (connectionGeneration.get() != generation || intentionalClose) return@launch
                val model = withContext(Dispatchers.IO) {
                    runCatching { conn.shell("getprop ro.product.model") }.getOrNull()
                }?.trim().orEmpty().ifBlank { info.model ?: "(unknown)" }
                val stillCurrent = synchronized(sessionLock) {
                    if (connectionGeneration.get() != generation || intentionalClose || connection !== conn) {
                        false
                    } else {
                        _connectionState.value = ConnectionState.Connected(info, model, transportLabel)
                        true
                    }
                }
                if (!stillCurrent) return@launch
                if (tcpHost != null && tcpPort != null) {
                    synchronized(sessionLock) {
                        if (connectionGeneration.get() == generation && connection === conn) {
                            currentHost = tcpHost
                            currentPort = tcpPort
                        }
                    }
                    _lastHost.value = tcpHost
                    _lastPort.value = tcpPort.toString()
                    viewModelScope.launch {
                        deviceStore.save(SavedDevice(tcpHost, tcpPort, model))
                        deviceStore.saveLastEndpoint(tcpHost, tcpPort)
                    }
                } else {
                    synchronized(sessionLock) {
                        if (connection === conn) {
                            currentHost = null
                            currentPort = null
                        }
                    }
                }
                if (serverBytes == null) {
                    serverBytes = withContext(Dispatchers.IO) {
                        getApplication<Application>().assets.open("scrcpy-server.jar").use { it.readBytes() }
                    }
                }
                val start = synchronized(sessionLock) {
                    if (connectionGeneration.get() != generation || intentionalClose || connection !== conn) {
                        false
                    } else {
                        keepConnection = true
                        true
                    }
                }
                if (start) {
                    startSession(conn, scope, generation)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                var wasCurrent = false
                synchronized(sessionLock) {
                    if (connectionGeneration.get() == generation && connection === created) {
                        connection = null
                        connectionScope = null
                        if (stateJob === createdStateJob) stateJob = null
                        _connectionState.value = ConnectionState.Error(errorMessage(t))
                        wasCurrent = true
                    }
                }
                if (wasCurrent) {
                    createdStateJob?.cancel()
                    runCatching { created?.close() }
                    scope.cancel()
                }
            } finally {
                if (!keepConnection) {
                    val cleanup = synchronized(sessionLock) {
                        val detached = created != null && connection === created
                        if (detached) {
                            connection = null
                            connectionScope = null
                        }
                        if (stateJob === createdStateJob) stateJob = null
                        detached || (created != null && connection !== created)
                    }
                    if (cleanup) {
                        createdStateJob?.cancel()
                        runCatching { created?.close() }
                        scope.cancel()
                    }
                }
            }
        }
        synchronized(sessionLock) {
            if (connectionGeneration.get() == generation) {
                connectionJob = job
            } else {
                job.cancel()
            }
        }
    }

    private fun startSession(conn: AdbConnection, scope: CoroutineScope, generation: Long) {
        synchronized(sessionLock) {
            startSessionLocked(conn, scope, generation)
        }
    }

    private fun startSessionLocked(conn: AdbConnection, scope: CoroutineScope, generation: Long) {
        val bytes = serverBytes ?: return
        if (connectionGeneration.get() != generation || intentionalClose) return
        // Detach any previous session on this same connection, but never a
        // session belonging to a newer connect generation.
        stopCurrentSession(conn, generation)
        if (connectionGeneration.get() != generation || intentionalClose) return
        val config = _settings.value.toScrcpyConfig()
        var newSession: ScrcpySession? = null
        val audioDisabled = AtomicBoolean(false)

        val sessionDecoder = VideoDecoder(
            onError = { error ->
                viewModelScope.launch {
                    if (session === newSession) {
                        handleSessionFailure(
                            newSession,
                            "Video decoder failed: ${error.message ?: error.javaClass.simpleName}",
                        )
                    }
                }
            },
            requestVideoReset = { enqueueControlFor(newSession, ControlMessages.resetVideo()) },
        )
        val sessionAudio = AudioPlayer { error ->
            viewModelScope.launch {
                if (session === newSession) {
                    onAudioError(newSession, audioDisabled, error)
                }
            }
        }
        val listener = object : ScrcpySession.Listener {
            override fun onVideoSize(width: Int, height: Int) {
                if (session !== newSession) return
                sessionDecoder.setVideoSize(width, height)
                synchronized(sessionLock) {
                    if (session !== newSession) return
                    val state = _mirrorState.value
                    if (state is MirrorState.Streaming) {
                        if (state.width != width || state.height != height) {
                            _mirrorState.value = state.copy(width = width, height = height)
                        }
                    } else {
                        _mirrorState.value = MirrorState.Streaming(
                            width = width,
                            height = height,
                            audio = config.audio,
                            audioDisabled = audioDisabled.get(),
                        )
                    }
                }
            }

            override fun onVideoPacket(data: ByteArray, ptsUs: Long, isConfig: Boolean, isKeyFrame: Boolean) {
                if (session !== newSession) return
                sessionDecoder.queue(data, ptsUs, isConfig, isKeyFrame)
            }

            override fun onAudioPacket(pcm: ByteArray) {
                if (session !== newSession) return
                if (config.audio && !audioDisabled.get()) sessionAudio.write(pcm)
            }

            override fun onAudioDisabled() {
                if (session !== newSession) return
                audioDisabled.set(true)
                synchronized(sessionLock) {
                    if (session !== newSession) return
                    val state = _mirrorState.value
                    if (state is MirrorState.Streaming && !state.audioDisabled) {
                        _mirrorState.value = state.copy(audioDisabled = true)
                    }
                }
            }

            override fun onClipboard(text: String) {
                if (session !== newSession) return
                viewModelScope.launch {
                    if (session !== newSession) return@launch
                    applyTargetClipboard(text)
                }
            }

            override fun onClipboardAck(sequence: Long) = Unit

            override fun onSessionEnded(error: Throwable?) {
                viewModelScope.launch {
                    if (session === newSession) {
                        handleSessionFailure(
                            newSession,
                            errorMessage(error ?: AdbException("Mirroring session ended")),
                        )
                    }
                }
            }
        }
        val createdSession = ScrcpySession(conn, bytes, config, scope, listener)
        newSession = createdSession
        val queue = ControlQueue()
        val installed = synchronized(sessionLock) {
            if (connectionGeneration.get() != generation ||
                intentionalClose ||
                connection !== conn
            ) {
                false
            } else {
                session = createdSession
                controlQueue = queue
                this@MainViewModel.decoder = sessionDecoder
                audioPlayer = sessionAudio
                _screenOff.value = false
                _mirrorState.value = MirrorState.Starting
                sessionDecoder.setSurface(currentSurface)
                true
            }
        }
        if (!installed) {
            sessionDecoder.close()
            sessionAudio.close()
            return
        }

        val newControlJob = scope.launch {
            try {
                while (true) {
                    val message = queue.take() ?: break
                    createdSession.sendControl(message)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                viewModelScope.launch {
                    if (session === newSession) {
                        handleSessionFailure(newSession, errorMessage(t))
                    }
                }
            }
        }
        val newSessionJob = scope.launch {
            try {
                createdSession.start()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                runCatching { createdSession.stop() }
                viewModelScope.launch {
                    if (session === newSession) {
                        handleSessionFailure(newSession, errorMessage(t))
                    }
                }
            }
        }
        synchronized(sessionLock) {
            if (session === createdSession) {
                controlJob = newControlJob
                sessionJob = newSessionJob
            } else {
                newControlJob.cancel()
                newSessionJob.cancel()
            }
        }
    }

    private data class SessionResources(
        val session: ScrcpySession?,
        val queue: ControlQueue?,
        val decoder: VideoDecoder?,
        val audioPlayer: AudioPlayer?,
        val controlJob: Job?,
        val sessionJob: Job?,
    )

    private fun detachSession(expected: ScrcpySession? = null): SessionResources? =
        synchronized(sessionLock) {
            if (expected != null && session !== expected) return null
            val resources = SessionResources(
                session = session,
                queue = controlQueue,
                decoder = decoder,
                audioPlayer = audioPlayer,
                controlJob = controlJob,
                sessionJob = sessionJob,
            )
            session = null
            controlQueue = null
            decoder = null
            audioPlayer = null
            controlJob = null
            sessionJob = null
            resources
        }

    private fun releaseSessionResources(resources: SessionResources) {
        resources.queue?.close()
        resources.controlJob?.cancel()
        resources.sessionJob?.cancel()
        resources.decoder?.close()
        resources.audioPlayer?.close()
    }

    private fun handleSessionFailure(expected: ScrcpySession?, message: String) {
        var restoreDisplay = false
        // Detach and publish the error atomically so a concurrent
        // disconnect/stop cannot overwrite or resurrect stale error state.
        val resources = synchronized(sessionLock) {
            val detached = detachSession(expected) ?: return
            restoreDisplay = _screenOff.value
            _screenOff.value = false
            _mirrorState.value = MirrorState.Error(message)
            detached
        }
        releaseSessionResources(resources)
        val failed = resources.session
        if (failed != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { failed.stop(restoreDisplay = restoreDisplay) }
            }
        }
    }

    private fun stopCurrentSession(
        expectedConnection: AdbConnection? = null,
        expectedGeneration: Long? = null,
    ): Job? {
        val resources: SessionResources
        val restoreDisplay: Boolean
        synchronized(sessionLock) {
            if (expectedGeneration != null && connectionGeneration.get() != expectedGeneration) return null
            if (expectedConnection != null && connection !== expectedConnection) return null
            restoreDisplay = _screenOff.value
            _screenOff.value = false
            resources = detachSession() ?: return null
        }
        releaseSessionResources(resources)
        val old = resources.session ?: return null
        return CoroutineScope(Dispatchers.IO).launch {
            runCatching { old.stop(restoreDisplay = restoreDisplay) }
        }
    }

    private fun closeConnectionAsync(
        conn: AdbConnection?,
        scope: CoroutineScope?,
        sessionStopJob: Job?,
    ) {
        if (conn == null && scope == null) return
        CoroutineScope(Dispatchers.IO).launch {
            sessionStopJob?.join()
            runCatching { conn?.close() }
            scope?.cancel()
        }
    }

    private fun onAudioError(expected: ScrcpySession?, disabled: AtomicBoolean, error: Throwable) {
        if (session !== expected) return
        disabled.set(true)
        synchronized(sessionLock) {
            if (session !== expected) return
            val state = _mirrorState.value
            if (state is MirrorState.Streaming && !state.audioDisabled) {
                _mirrorState.value = state.copy(audioDisabled = true)
            }
        }
    }

    private fun errorMessage(t: Throwable): String = when (t) {
        is AdbException -> t.message ?: "ADB connection failed."
        is SecurityException -> "USB permission denied. Allow access to the target phone to continue."
        else -> t.message?.takeIf { it.isNotBlank() } ?: "Connection failed."
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().unregisterReceiver(usbReceiver) }
        runCatching { clipboardManager.removePrimaryClipChangedListener(primaryClipListener) }
        discoveryJob?.cancel()
        mdnsDiscovery?.stop()
        mdnsDiscovery = null
        qrGeneration++
        stopQrPairingWork()
        diagnosticsJob?.cancel()
        diagnosticsJob = null
        val stopJob: Job?
        val oldConnection: AdbConnection?
        val oldScope: CoroutineScope?
        synchronized(sessionLock) {
            intentionalClose = true
            connectionGeneration.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = null
            stateJob?.cancel()
            stateJob = null
            stopJob = stopCurrentSession()
            oldConnection = connection
            oldScope = connectionScope
            connection = null
            connectionScope = null
            currentSurface = null
        }
        closeConnectionAsync(oldConnection, oldScope, stopJob)
        super.onCleared()
    }

    data class ControllerSettings(
        val maxSize: Int = 1280,
        val bitrateMbps: Int = 4,
        val audio: Boolean = false,
    ) {
        fun toScrcpyConfig(): ScrcpyConfig = ScrcpyConfig(
            maxSize = maxSize,
            videoBitRate = bitrateMbps * 1_000_000,
            audio = audio,
        )
    }

    data class DiscoveryState(
        val scanning: Boolean = false,
        val endpoints: List<DiscoveredEndpoint> = emptyList(),
        val localAddresses: List<String> = emptyList(),
    )

    sealed interface QrPairingState {
        data object Idle : QrPairingState
        data class Waiting(val offer: QrPairingOffer) : QrPairingState
        data class Pairing(
            val offer: QrPairingOffer,
            val host: String,
            val port: Int,
        ) : QrPairingState
        data class Paired(
            val host: String,
            val port: Int,
            val message: String,
        ) : QrPairingState
        data class Failed(val message: String) : QrPairingState
    }

    sealed interface ConnectionState {
        data object Idle : ConnectionState
        data object RequestingPermission : ConnectionState
        data object Connecting : ConnectionState
        data object WaitingForAuthorization : ConnectionState
        data class Connected(
            val info: DeviceInfo,
            val model: String?,
            val transportLabel: String,
        ) : ConnectionState
        data class Error(val message: String) : ConnectionState
    }

    sealed interface MirrorState {
        data object Idle : MirrorState
        data object Starting : MirrorState
        data class Streaming(
            val width: Int,
            val height: Int,
            val audio: Boolean,
            val audioDisabled: Boolean = false,
        ) : MirrorState
        data class Error(val message: String) : MirrorState
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.gj.scrcpycontroller.USB_PERMISSION"
        private const val QR_PAIRING_TIMEOUT_MS = 120_000L
        private const val POST_PAIRING_CONNECT_TIMEOUT_MS = 10_000L
        private const val RECONNECT_ATTEMPT_TIMEOUT_MS = 25_000L
        private const val NOTICE_THROTTLE_MS = 250L
    }
}

/**
 * Bounded FIFO for scrcpy control messages. When the queue is full, touch
 * move events are coalesced away first; key, touch down/up, and session
 * control messages are never dropped, so gestures cannot leave a pointer down.
 */
private class ControlQueue {
    private val lock = Any()
    private val available = Channel<Unit>(Channel.CONFLATED)
    private val pending = ArrayDeque<ByteArray>()
    private var closed = false

    fun offer(message: ByteArray) {
        synchronized(lock) {
            if (closed) return
            if (pending.size >= MAX_PENDING) {
                if (isTouchMove(message)) return
                val moveIndex = pending.indexOfFirst(::isTouchMove)
                if (moveIndex >= 0) pending.removeAt(moveIndex)
            }
            pending.addLast(message)
        }
        available.trySend(Unit)
    }

    suspend fun take(): ByteArray? {
        while (true) {
            val message = synchronized(lock) {
                if (closed) return null
                if (pending.isNotEmpty()) pending.removeFirst() else null
            }
            if (message != null) return message
            if (available.receiveCatching().isClosed) return null
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            pending.clear()
        }
        available.close()
    }

    companion object {
        private const val MAX_PENDING = 256

        private fun isTouchMove(message: ByteArray): Boolean =
            message.size >= 2 &&
                (message[0].toInt() and 0xFF) == ControlMessages.TYPE_INJECT_TOUCH_EVENT &&
                (message[1].toInt() and 0xFF) == ControlMessages.ACTION_MOVE
    }
}
