package com.gj.scrcpycontroller.net

import com.gj.scrcpy.adb.AdbException
import com.gj.scrcpy.adb.AdbKey
import com.gj.scrcpy.adb.AdbTlsUpgradeable
import com.gj.scrcpy.adb.AdbTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * TCP transport for wireless ADB, including Android 11+ STLS upgrade to TLS
 * 1.3 with the app's ADB client certificate.
 */
class TcpTransport private constructor(
    private val host: String,
    private val port: Int,
    private val key: AdbKey,
    private var socket: Socket,
) : AdbTlsUpgradeable {
    private val closed = AtomicBoolean(false)
    private val ioLock = Any()
    private val writeLock = Any()

    @Volatile
    private var input: InputStream = socket.getInputStream()

    @Volatile
    private var output: OutputStream = socket.getOutputStream()

    override val isOpen: Boolean
        get() = !closed.get() && !socket.isClosed

    override suspend fun readFully(buffer: ByteArray): Boolean = withContext(Dispatchers.IO) {
        var offset = 0
        while (offset < buffer.size) {
            if (closed.get()) return@withContext false
            val count = try {
                input.read(buffer, offset, buffer.size - offset)
            } catch (e: SocketException) {
                return@withContext false
            } catch (e: IOException) {
                return@withContext false
            }
            if (count < 0) return@withContext false
            if (count == 0) continue
            offset += count
        }
        true
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        if (closed.get()) throw IOException("TCP transport is closed")
        synchronized(writeLock) {
            output.write(data)
            output.flush()
        }
    }

    override suspend fun upgradeTls(): AdbTransport = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            if (closed.get()) throw AdbException("Connection closed before TLS upgrade")
            try {
                val raw = socket
                val ssl = AdbTls.upgrade(
                    socket = raw,
                    host = host,
                    port = port,
                    key = key,
                    protocols = null,
                )
                socket = ssl
                input = ssl.inputStream
                output = ssl.outputStream
                ssl.soTimeout = 0
                this@TcpTransport
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw AdbException("TLS upgrade failed: ${t.message ?: t.javaClass.simpleName}", t)
            }
        }
    }

    override suspend fun close() {
        if (closed.compareAndSet(false, true)) {
            withContext(Dispatchers.IO) {
                synchronized(ioLock) {
                    runCatching { socket.close() }
                }
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8_000

        /** Blocking TCP connect; call from an IO dispatcher. */
        fun connect(host: String, port: Int, key: AdbKey): TcpTransport {
            val trimmed = host.trim().removePrefix("[").removeSuffix("]")
            if (trimmed.isEmpty()) throw AdbException("Enter the target IP address or hostname.")
            if (port !in 1..65535) throw AdbException("Port must be between 1 and 65535.")
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(trimmed, port), CONNECT_TIMEOUT_MS)
                return TcpTransport(trimmed, port, key, socket)
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw AdbException(
                    "Could not connect to $trimmed:$port (${t.message ?: t.javaClass.simpleName})",
                    t,
                )
            }
        }
    }
}
