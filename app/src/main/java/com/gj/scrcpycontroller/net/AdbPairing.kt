package com.gj.scrcpycontroller.net

import com.gj.scrcpy.adb.AdbException
import com.gj.scrcpy.adb.AdbKey
import com.gj.scrcpy.adb.AdbPairingProtocol
import com.gj.scrcpy.adb.Spake2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.conscrypt.Conscrypt
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Android 11+ wireless-debugging pairing client (the same flow as `adb pair`):
 * TLS 1.3 with the app's ADB client certificate, Conscrypt keying-material
 * export, SPAKE2 over Ed25519 with the shared secret + exported key, then
 * AES-128-GCM PeerInfo exchange carrying the ADB public key.
 *
 * The shared secret is either the six-digit pairing code read from the target
 * or the password from our QR code after the target scans it.
 */
object AdbPairing {
    suspend fun pair(hostInput: String, portInput: String, codeInput: String, key: AdbKey): String =
        withContext(Dispatchers.IO) {
            val host = hostInput.trim().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) throw AdbException("Enter the target IP address or hostname.")
            val port = portInput.trim().toIntOrNull()
                ?: throw AdbException("Enter the pairing port shown on the target.")
            if (port !in 1..65535) throw AdbException("Pairing port must be between 1 and 65535.")
            val code = codeInput.trim()
            if (code.length != 6 || code.any { !it.isDigit() }) {
                throw AdbException("Enter the 6-digit pairing code shown on the target.")
            }

            pairOverSocket(host, port, code, key, qr = false)
            "Paired with $host. On the target, close pairing and connect using the Wireless debugging port (not the pairing port), or scan the network."
        }

    /** Pair using the password in the QR code scanned by the target. */
    suspend fun pairWithQrCode(hostInput: String, port: Int, password: String, key: AdbKey): String =
        withContext(Dispatchers.IO) {
            val host = hostInput.trim().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) throw AdbException("Enter the target IP address or hostname.")
            if (port !in 1..65535) throw AdbException("Pairing port must be between 1 and 65535.")
            if (password.isEmpty() || password.any { it.code !in 0x21..0x7E }) {
                throw AdbException("The QR pairing secret is invalid. Generate a new QR code.")
            }

            pairOverSocket(host, port, password, key, qr = true)
            "Paired with $host. On the target, close the QR scanner and connect using the Wireless debugging port (not the pairing port), or scan the network."
        }

    private fun pairOverSocket(host: String, port: Int, secret: String, key: AdbKey, qr: Boolean) {
        val raw = Socket()
        try {
            raw.tcpNoDelay = true
            try {
                raw.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            } catch (t: Throwable) {
                throw AdbException(
                    "Could not connect to pairing port $host:$port (${t.message ?: t.javaClass.simpleName})",
                    t,
                )
            }
            raw.soTimeout = SOCKET_TIMEOUT_MS

            val ssl = try {
                AdbTls.upgrade(
                    socket = raw,
                    host = host,
                    port = port,
                    key = key,
                    protocols = arrayOf("TLSv1.3"),
                )
            } catch (t: Throwable) {
                val screen = if (qr) {
                    "the target's Pair device with QR code scanner"
                } else {
                    "the Pair device with pairing code screen"
                }
                throw AdbException(
                    "Pairing TLS handshake failed. Keep $screen open and retry. " +
                        (t.message ?: t.javaClass.simpleName),
                    t,
                )
            }
            try {
                ssl.soTimeout = SOCKET_TIMEOUT_MS
                val input = DataInputStream(BufferedInputStream(ssl.inputStream))
                val output = ssl.outputStream

                val exported = try {
                    Conscrypt.exportKeyingMaterial(
                        ssl,
                        AdbPairingProtocol.EXPORTED_KEY_LABEL,
                        null,
                        AdbPairingProtocol.EXPORTED_KEY_SIZE,
                    )
                } catch (t: Throwable) {
                    throw AdbException(
                        "TLS keying-material export failed: ${t.message ?: t.javaClass.simpleName}",
                        t,
                    )
                } ?: throw AdbException("TLS keying-material export returned no data.")
                if (exported.size != AdbPairingProtocol.EXPORTED_KEY_SIZE) {
                    throw AdbException("Unexpected TLS keying-material length: ${exported.size}")
                }

                val password = secret.toByteArray(Charsets.US_ASCII) + exported
                val spake = Spake2.newClient()
                val myMsg = spake.generateMsg(password)
                output.write(
                    AdbPairingProtocol.encodeFrame(AdbPairingProtocol.TYPE_SPAKE2_MSG, myMsg),
                )
                output.flush()

                val peerFrame = AdbPairingProtocol.readFrame(input)
                    ?: throw AdbException("Pairing timed out before the target replied.")
                if (peerFrame.first != AdbPairingProtocol.TYPE_SPAKE2_MSG) {
                    throw AdbException("Unexpected pairing message type: ${peerFrame.first}")
                }
                val keyMaterial = try {
                    spake.processMsg(peerFrame.second, 64)
                } catch (t: Throwable) {
                    throw AdbException(
                        if (qr) {
                            "QR pairing was rejected or expired. Generate a new QR code on the controller and scan it again."
                        } else {
                            "Pairing code was rejected or expired. Get a new code on the target and retry."
                        },
                        t,
                    )
                }

                val aesKey = AdbPairingProtocol.aesKey(keyMaterial)
                val encryptBox = AdbPairingProtocol.AesGcmBox(aesKey)
                val decryptBox = AdbPairingProtocol.AesGcmBox(aesKey)

                val peerInfo = AdbPairingProtocol.buildPeerInfo(key.publicKeyString)
                output.write(
                    AdbPairingProtocol.encodeFrame(
                        AdbPairingProtocol.TYPE_PEER_INFO,
                        encryptBox.encrypt(peerInfo),
                    ),
                )
                output.flush()

                val confirmation = AdbPairingProtocol.readFrame(input)
                    ?: throw AdbException("Pairing timed out while waiting for the target's confirmation.")
                if (confirmation.first != AdbPairingProtocol.TYPE_PEER_INFO) {
                    throw AdbException("Unexpected pairing confirmation type: ${confirmation.first}")
                }
                val decrypted = try {
                    decryptBox.decrypt(confirmation.second)
                } catch (t: Throwable) {
                    throw AdbException(
                        if (qr) {
                            "QR pairing failed or expired. Generate a new QR code on the controller and scan it again."
                        } else {
                            "Pairing failed: wrong or expired code. Get a new code on the target and retry."
                        },
                        t,
                    )
                }
                if (decrypted.isEmpty() ||
                    (decrypted[0].toInt() and 0xFF) != AdbPairingProtocol.TYPE_ADB_DEVICE_GUID
                ) {
                    throw AdbException("Pairing failed: the target returned an unexpected response.")
                }
            } finally {
                runCatching { ssl.close() }
            }
        } finally {
            runCatching { raw.close() }
        }
    }

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val SOCKET_TIMEOUT_MS = 15_000
}
