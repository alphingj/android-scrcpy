package com.gj.scrcpy.adb

/**
 * Byte stream to an adbd transport (USB bulk endpoints or a TCP socket).
 * Header and payload writes stay separate calls from AdbConnection so USB
 * sends them as separate bulk transfers.
 */
interface AdbTransport {
    val isOpen: Boolean

    /** Fill [buffer] completely. Returns false on EOF or a closed transport. */
    suspend fun readFully(buffer: ByteArray): Boolean

    /** Write all bytes in [data]. */
    suspend fun write(data: ByteArray)

    suspend fun close()
}

/**
 * Optional capability for transports that can upgrade an established plain
 * connection to TLS after an ADB STLS exchange (Android 11+ wireless debugging).
 */
interface AdbTlsUpgradeable : AdbTransport {
    suspend fun upgradeTls(): AdbTransport
}

class AdbException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class AdbConnectionState {
    Connecting,
    WaitingForAuthorization,
    Connected,
    Disconnected,
}

data class DeviceInfo(
    val banner: String,
    val properties: Map<String, String>,
    val features: Set<String>,
) {
    val model: String? get() = properties["ro.product.model"]
    val device: String? get() = properties["ro.product.device"]
    val productName: String? get() = properties["ro.product.name"]

    companion object {
        fun parseBanner(banner: String): DeviceInfo {
            val pieces = banner.split(':')
            val props = mutableMapOf<String, String>()
            val body = pieces.getOrNull(2).orEmpty()
            for (entry in body.split(';')) {
                val eq = entry.indexOf('=')
                if (eq > 0) {
                    props[entry.substring(0, eq)] = entry.substring(eq + 1)
                }
            }
            val features = props["features"]
                ?.split(',')
                ?.filter { it.isNotBlank() }
                ?.toSet()
                .orEmpty()
            return DeviceInfo(banner, props, features)
        }
    }
}
