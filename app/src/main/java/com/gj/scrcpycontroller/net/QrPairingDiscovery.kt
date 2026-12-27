package com.gj.scrcpycontroller.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Waits for the target's ADB pairing server that was started by scanning our
 * QR code. The target advertises it as `_adb-tls-pairing._tcp` with the exact
 * random service name from the QR payload.
 */
class QrPairingDiscovery(
    context: Context,
    private val expectedServiceName: String,
    private val onFound: (DiscoveredEndpoint) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val nsdManager =
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var queue = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    private var listener: NsdManager.DiscoveryListener? = null
    private var worker: Job? = null

    @Volatile
    private var running = false

    fun start() {
        stop()
        running = true
        queue = Channel(Channel.UNLIMITED)
        worker = scope.launch {
            for (info in queue) {
                if (!running) break
                if (info.serviceName != expectedServiceName) continue
                val resolved = resolveWithRetry(info) ?: continue
                if (!running) break
                if (resolved.serviceName != expectedServiceName) continue
                val host = resolved.host?.hostAddress ?: continue
                val port = resolved.port
                if (port !in 1..65535) continue
                running = false
                onFound(
                    DiscoveredEndpoint(
                        name = resolved.serviceName ?: expectedServiceName,
                        host = host,
                        port = port,
                        source = "QR pairing",
                    ),
                )
                break
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (running && serviceInfo.serviceName == expectedServiceName) {
                    queue.trySend(serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (!running) return
                running = false
                onError("Could not start QR pairing discovery (network error $errorCode).")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        listener = discoveryListener
        runCatching {
            nsdManager.discoverServices(
                SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                discoveryListener,
            )
        }.onFailure {
            if (running) {
                running = false
                onError("Could not start QR pairing discovery.")
            }
        }
    }

    fun stop() {
        running = false
        listener?.let { runCatching { nsdManager.stopServiceDiscovery(it) } }
        listener = null
        worker?.cancel()
        worker = null
        queue.close()
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveWithRetry(info: NsdServiceInfo): NsdServiceInfo? {
        repeat(3) { attempt ->
            val resolved = suspendCancellableCoroutine<NsdServiceInfo?> { continuation ->
                val resolveListener = object : NsdManager.ResolveListener {
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        if (continuation.isActive) continuation.resume(serviceInfo)
                    }

                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                try {
                    nsdManager.resolveService(info, resolveListener)
                } catch (t: Throwable) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            if (resolved != null) return resolved
            if (attempt < 2) delay(250)
        }
        return null
    }

    companion object {
        private const val SERVICE_TYPE = "_adb-tls-pairing._tcp"
    }
}
