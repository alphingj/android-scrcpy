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
 * After QR pairing succeeds, waits for the target's `_adb-tls-connect._tcp`
 * service on the host that was just paired. Android 11+ advertises the wireless
 * debugging port there, which is different from the pairing port.
 */
class PostPairingDiscovery(
    context: Context,
    private val pairedHost: String,
    private val onFound: (DiscoveredEndpoint) -> Unit,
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
                val resolved = resolveWithRetry(info) ?: continue
                if (!running) break
                val host = resolved.host?.hostAddress ?: continue
                if (!matchesPairedHost(host, pairedHost)) continue
                val port = resolved.port
                if (port !in 1..65535) continue
                running = false
                onFound(
                    DiscoveredEndpoint(
                        name = resolved.serviceName?.takeIf { it.isNotBlank() } ?: host,
                        host = host,
                        port = port,
                        source = "Wireless debugging",
                    ),
                )
                break
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (running) queue.trySend(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                running = false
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
            running = false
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
        private const val SERVICE_TYPE = "_adb-tls-connect._tcp"
    }
}

/** Same-host test that keeps unrelated wireless debugging targets out of the post-pair connect. */
internal fun matchesPairedHost(candidateHost: String?, pairedHost: String): Boolean {
    val candidate = candidateHost?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return false
    val paired = pairedHost.trim().removePrefix("[").removeSuffix("]")
    if (candidate.isEmpty() || paired.isEmpty()) return false
    return candidate.equals(paired, ignoreCase = true)
}
