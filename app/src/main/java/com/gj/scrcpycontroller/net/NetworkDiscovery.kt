package com.gj.scrcpycontroller.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.coroutines.resume

data class DiscoveredEndpoint(
    val name: String,
    val host: String,
    val port: Int,
    val source: String,
) {
    val endpoint: String get() = "$host:$port"
}

/** Discovers adb tcpip and Android 11+ wireless debugging services via mDNS. */
class MdnsDiscovery(
    context: Context,
    private val onFound: (DiscoveredEndpoint) -> Unit,
) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var resolveJob: Job? = null

    @Volatile
    private var running = false

    fun start() {
        stop()
        running = true
        val queue = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        resolveJob = scope.launch {
            for (info in queue) {
                if (!running) break
                resolveWithRetry(info)?.let { resolved ->
                    val host = resolved.host?.hostAddress ?: return@let
                    if (resolved.port in 1..65535) {
                        onFound(
                            DiscoveredEndpoint(
                                name = resolved.serviceName?.takeIf { it.isNotBlank() } ?: host,
                                host = host,
                                port = resolved.port,
                                source = "mDNS",
                            ),
                        )
                    }
                }
                delay(100)
            }
        }
        for (type in SERVICE_TYPES) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (running) queue.trySend(serviceInfo)
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    runCatching { nsdManager.stopServiceDiscovery(this) }
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            runCatching {
                nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                listeners += listener
            }
        }
    }

    fun stop() {
        running = false
        for (listener in listeners) {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        listeners.clear()
        resolveJob?.cancel()
        resolveJob = null
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveWithRetry(info: NsdServiceInfo): NsdServiceInfo? {
        repeat(2) { attempt ->
            val resolved = suspendCancellableCoroutine<NsdServiceInfo?> { continuation ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        if (continuation.isActive) continuation.resume(serviceInfo)
                    }

                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                try {
                    nsdManager.resolveService(info, listener)
                } catch (t: Throwable) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            if (resolved != null) return resolved
            if (attempt == 0) delay(200)
        }
        return null
    }

    companion object {
        private val SERVICE_TYPES = listOf("_adb._tcp", "_adb-tls-connect._tcp")
    }
}

/** Local IPv4 interface discovery and /24 port 5555 scan for tcpip adbd targets. */
object LanScanner {
    suspend fun localIpv4Addresses(): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            NetworkInterface.getNetworkInterfaces()
                ?.toList()
                .orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && it.isSiteLocalAddress }
                .mapNotNull { it.hostAddress }
                .distinct()
        }.getOrDefault(emptyList())
    }

    suspend fun scan(port: Int = 5555, timeoutMs: Int = 250): List<DiscoveredEndpoint> {
        val local = localIpv4Addresses()
        val prefixes = local.mapNotNull { address ->
            val dot = address.lastIndexOf('.')
            if (dot > 0) address.substring(0, dot) else null
        }.distinct()
        if (prefixes.isEmpty()) return emptyList()
        val localSet = local.toSet()
        val semaphore = Semaphore(32)
        return coroutineScope {
            prefixes.flatMap { prefix ->
                (1..254).mapNotNull { host ->
                    val ip = "$prefix.$host"
                    if (ip in localSet) return@mapNotNull null
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val socket = Socket()
                            try {
                                socket.tcpNoDelay = true
                                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                                DiscoveredEndpoint(ip, ip, port, "LAN scan")
                            } catch (t: Throwable) {
                                null
                            } finally {
                                runCatching { socket.close() }
                            }
                        }
                    }
                }
            }.awaitAll().filterNotNull().sortedBy { it.host }
        }
    }
}
