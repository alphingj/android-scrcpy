package com.gj.scrcpy.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AdbConnection(
    @Volatile
    private var transport: AdbTransport,
    private val key: AdbKey,
    parentScope: CoroutineScope,
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val internalScope = CoroutineScope(parentScope.coroutineContext + job)
    private val writeMutex = Mutex()
    private val streamLock = Any()
    private val streams = mutableMapOf<Int, AdbStream>()
    private val nextLocalId = AtomicInteger(1)
    private val connectionDeferred = CompletableDeferred<DeviceInfo>()
    private val finalized = AtomicBoolean(false)

    private val _state = MutableStateFlow(AdbConnectionState.Connecting)
    val state: StateFlow<AdbConnectionState> = _state.asStateFlow()

    @Volatile
    private var deviceInfo: DeviceInfo? = null

    @Volatile
    private var maxPayload: Int = AdbConstants.MAX_PAYLOAD

    private var authTokens = 0
    private var sentPublicKey = false
    private var readJob: Job? = null

    fun deviceInfo(): DeviceInfo? = deviceInfo

    suspend fun connect(): DeviceInfo {
        if (finalized.get()) throw AdbException("Connection is closed")
        readJob = internalScope.launch(Dispatchers.IO) { readLoop() }
        sendPacket(AdbPacket(AdbConstants.A_CNXN, AdbConstants.A_VERSION, AdbConstants.MAX_PAYLOAD, HOST_BANNER))
        val info = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connectionDeferred.await() }
        if (info == null) {
            val waiting = _state.value == AdbConnectionState.WaitingForAuthorization
            close()
            throw AdbException(
                if (waiting) {
                    "Timed out waiting for authorization. Tap Allow USB debugging on the target, then retry."
                } else {
                    "Timed out connecting to target."
                },
            )
        }
        return info
    }

    suspend fun openStream(destination: String): AdbStream {
        if (deviceInfo == null || finalized.get()) throw AdbException("Not connected")
        val localId = nextLocalId.getAndIncrement()
        if (localId == 0) throw AdbException("Stream id exhausted")
        val stream = AdbStream(this, localId, destination, internalScope)
        synchronized(streamLock) { streams[localId] = stream }
        val payload = (destination + "\u0000").toByteArray(Charsets.UTF_8)
        try {
            sendPacket(AdbPacket(AdbConstants.A_OPEN, localId, 0, payload))
            stream.awaitOpened()
        } catch (t: Throwable) {
            removeStream(localId)
            runCatching { stream.close() }
            throw t
        }
        return stream
    }

    suspend fun shell(command: String): String {
        val stream = openStream("shell:$command")
        return try {
            String(stream.readAll(), Charsets.UTF_8)
        } finally {
            stream.close()
        }
    }

    suspend fun push(
        remotePath: String,
        data: ByteArray,
        mode: Int = AdbSync.REGULAR_FILE_MODE_0644,
        mtime: Int = 0,
    ) {
        val stream = openStream("sync:")
        try {
            stream.write(AdbSync.encodeSendV1(remotePath, data, mode, mtime))
            val response = stream.readExact(8)
            val id = String(response, 0, 4, Charsets.US_ASCII)
            val length = (response[4].toInt() and 0xFF) or
                ((response[5].toInt() and 0xFF) shl 8) or
                ((response[6].toInt() and 0xFF) shl 16) or
                ((response[7].toInt() and 0xFF) shl 24)
            when (id) {
                AdbSync.ID_OKAY_STRING -> return
                AdbSync.ID_FAIL_STRING -> {
                    val message = if (length > 0) {
                        String(stream.readExact(length), Charsets.UTF_8)
                    } else {
                        "unknown error"
                    }
                    throw AdbException("Push to $remotePath failed: $message")
                }
                else -> throw AdbException("Unexpected sync response: $id")
            }
        } finally {
            stream.close()
        }
    }

    /**
     * Streams [input] to [remotePath] with the ADB sync SEND v1 protocol.
     * Data is sent in chunks as it is read; returns total bytes written.
     */
    suspend fun pushStream(
        remotePath: String,
        input: InputStream,
        mode: Int = AdbSync.REGULAR_FILE_MODE_0644,
        mtime: Int = 0,
        onProgress: (Long) -> Unit = {},
    ): Long {
        if (remotePath.isBlank()) throw AdbException("Enter a destination path on the target.")
        val stream = openStream("sync:")
        try {
            stream.write(AdbSync.encodeSendHeader(remotePath, mode))
            val buffer = ByteArray(AdbSync.SYNC_DATA_MAX)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                stream.write(AdbSync.encodeDataChunk(buffer, 0, read))
                total += read
                onProgress(total)
            }
            stream.write(AdbSync.encodeDone(mtime))
            val response = stream.readExact(8)
            return when (val parsed = AdbSync.parseSendResponse(response)) {
                AdbSync.SendResponse.Okay -> total
                is AdbSync.SendResponse.Fail -> {
                    val message = if (parsed.length > 0) {
                        String(stream.readExact(parsed.length), Charsets.UTF_8)
                    } else {
                        "unknown error"
                    }
                    throw AdbException("Push to $remotePath failed: $message")
                }
            }
        } finally {
            stream.close()
        }
    }

    /**
     * Pulls a single file from the target with the ADB sync RECV v1 protocol.
     * Data chunks are delivered to [onData] as they arrive; returns total bytes.
     */
    suspend fun pull(remotePath: String, onData: suspend (ByteArray) -> Unit): Long {
        if (remotePath.isBlank()) throw AdbException("Enter a file path on the target.")
        val stream = openStream("sync:")
        try {
            stream.write(AdbSync.encodeRecv(remotePath))
            var total = 0L
            while (true) {
                val header = AdbSync.parseRecvHeader(stream.readExact(8))
                when (header) {
                    is AdbSync.RecvHeader.Data -> {
                        val data = stream.readExact(header.length)
                        onData(data)
                        total += data.size
                    }
                    AdbSync.RecvHeader.Done -> return total
                    is AdbSync.RecvHeader.Fail -> {
                        val message = String(stream.readExact(header.length), Charsets.UTF_8)
                        throw AdbException("Pull $remotePath failed: $message")
                    }
                }
            }
        } finally {
            stream.close()
        }
    }

    suspend fun close() {
        finalizeConnection(null)
        runCatching { transport.close() }
        job.cancel()
    }

    internal suspend fun sendPacket(packet: AdbPacket) {
        val header = packet.encodeHeader()
        writeMutex.withLock {
            if (finalized.get()) throw AdbException("Connection is closed")
            transport.write(header)
            if (packet.payload.isNotEmpty()) {
                transport.write(packet.payload)
            }
        }
    }

    internal fun maxPayload(): Int = maxPayload

    internal fun removeStream(localId: Int): AdbStream? =
        synchronized(streamLock) { streams.remove(localId) }

    private suspend fun readLoop() {
        try {
            val headerBytes = ByteArray(AdbConstants.HEADER_SIZE)
            while (true) {
                if (!transport.readFully(headerBytes)) {
                    finalizeConnection(AdbException("Target disconnected"))
                    runCatching { transport.close() }
                    return
                }
                val header = AdbPacket.parseHeader(headerBytes)
                val payload = if (header.dataLength > 0) ByteArray(header.dataLength) else ByteArray(0)
                if (payload.isNotEmpty() && !transport.readFully(payload)) {
                    finalizeConnection(AdbException("Target disconnected mid-packet"))
                    runCatching { transport.close() }
                    return
                }
                handlePacket(AdbPacket(header.command, header.arg0, header.arg1, payload))
                if (finalized.get()) return
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val error = if (t is AdbException) t else AdbException(t.message ?: "ADB connection failed", t)
            finalizeConnection(error)
            runCatching { transport.close() }
        }
    }

    private suspend fun handlePacket(packet: AdbPacket) {
        when (packet.command) {
            AdbConstants.A_CNXN -> {
                val banner = String(packet.payload, Charsets.UTF_8)
                if (packet.arg1 > 0) {
                    maxPayload = minOf(maxPayload, packet.arg1)
                }
                val info = DeviceInfo.parseBanner(banner)
                deviceInfo = info
                _state.value = AdbConnectionState.Connected
                connectionDeferred.complete(info)
            }
            AdbConstants.A_AUTH -> {
                if (packet.arg0 == AdbConstants.AUTH_TOKEN) {
                    handleAuthToken(packet.payload)
                }
            }
            AdbConstants.A_STLS -> {
                val upgradeable = transport as? AdbTlsUpgradeable
                    ?: throw AdbException("Target requires ADB TLS, which this transport does not support")
                val version = packet.arg0.takeIf { it != 0 } ?: AdbConstants.A_STLS_VERSION
                sendPacket(AdbPacket(AdbConstants.A_STLS, version, 0))
                transport = upgradeable.upgradeTls()
            }
            AdbConstants.A_OKAY -> {
                val localId = packet.arg1
                val remoteId = packet.arg0
                val stream = synchronized(streamLock) { streams[localId] } ?: return
                if (remoteId == 0) return
                stream.onOkay(remoteId)
            }
            AdbConstants.A_WRTE -> {
                val localId = packet.arg1
                val remoteId = packet.arg0
                val stream = synchronized(streamLock) { streams[localId] } ?: return
                if (remoteId == 0) return
                // The stream acknowledges the packet only after it has
                // buffered the payload, providing backpressure per stream
                // without blocking the shared connection read loop.
                stream.onWritePacket(remoteId, packet.payload)
            }
            AdbConstants.A_CLSE -> {
                val localId = packet.arg1
                val stream = removeStream(localId) ?: return
                stream.onClosed(null)
            }
            AdbConstants.A_SYNC -> Unit
        }
    }

    private suspend fun handleAuthToken(token: ByteArray) {
        authTokens++
        if (authTokens == 1) {
            if (token.size != AdbConstants.TOKEN_SIZE) {
                throw AdbException("Unexpected ADB auth token size: ${token.size}")
            }
            sendPacket(AdbPacket(AdbConstants.A_AUTH, AdbConstants.AUTH_SIGNATURE, 0, key.signToken(token)))
        } else {
            if (!sentPublicKey) {
                sentPublicKey = true
                _state.value = AdbConnectionState.WaitingForAuthorization
            }
            sendPacket(AdbPacket(AdbConstants.A_AUTH, AdbConstants.AUTH_RSAPUBLICKEY, 0, key.publicKeyPayload()))
        }
    }

    private fun finalizeConnection(cause: Throwable?) {
        if (!finalized.compareAndSet(false, true)) return
        _state.value = AdbConnectionState.Disconnected
        val error = cause ?: AdbException("Connection closed")
        if (!connectionDeferred.isCompleted) {
            connectionDeferred.completeExceptionally(error)
        }
        val remaining = synchronized(streamLock) {
            val list = streams.values.toList()
            streams.clear()
            list
        }
        for (stream in remaining) {
            stream.onClosed(if (cause != null) error else null)
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 120_000L
        private val HOST_BANNER = "host::".toByteArray(Charsets.UTF_8)
    }
}

class AdbStream internal constructor(
    private val connection: AdbConnection,
    val localId: Int,
    val destination: String,
    private val scope: CoroutineScope,
) {
    private data class Incoming(val remoteId: Int, val data: ByteArray)

    private val opened = CompletableDeferred<Int>()
    private val incoming = Channel<Incoming>(Channel.UNLIMITED)
    private val chunks = Channel<ByteArray>(CHANNEL_CAPACITY)
    private val readMutex = Mutex()
    private val writeMutex = Mutex()
    private val ackLock = Any()
    private val stateLock = Any()
    private val deliveryJob = scope.launch(Dispatchers.IO) { deliverIncoming() }

    private var currentChunk: ByteArray = ByteArray(0)
    private var currentPos = 0
    private var pendingAck: CompletableDeferred<Unit>? = null
    private var localClosed = false
    private var remoteClosed = false

    @Volatile
    private var closedError: Throwable? = null

    @Volatile
    private var remoteId: Int? = null

    internal suspend fun awaitOpened(): Int {
        val id = withTimeoutOrNull(OPEN_TIMEOUT_MS) { opened.await() }
        if (id == null) {
            throw AdbException("Timed out opening ADB stream: $destination")
        }
        return id
    }

    internal fun onOkay(remote: Int) {
        var first = false
        synchronized(stateLock) {
            if (remoteId == null) {
                remoteId = remote
                first = true
            }
        }
        if (first) {
            if (!opened.isCompleted) opened.complete(remote)
        }
        val ack = synchronized(ackLock) {
            val pending = pendingAck
            pendingAck = null
            pending
        }
        if (ack != null && !ack.isCompleted) ack.complete(Unit)
    }

    internal fun onWritePacket(remoteId: Int, data: ByteArray) {
        if (data.isEmpty()) {
            // Even an empty WRTE consumes flow-control credit and expects OKAY.
            incoming.trySend(Incoming(remoteId, data))
            return
        }
        incoming.trySend(Incoming(remoteId, data))
    }

    private suspend fun deliverIncoming() {
        try {
            for (packet in incoming) {
                if (packet.data.isNotEmpty()) {
                    chunks.send(packet.data)
                }
                connection.sendPacket(AdbPacket(AdbConstants.A_OKAY, localId, packet.remoteId))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            // The stream or connection closed while delivering.
        }
    }

    internal fun onClosed(error: Throwable?) {
        synchronized(stateLock) {
            remoteClosed = true
            if (error != null) closedError = error
        }
        if (!opened.isCompleted) {
            opened.completeExceptionally(error ?: AdbException("Stream closed before opening"))
        }
        val ack = synchronized(ackLock) {
            val pending = pendingAck
            pendingAck = null
            pending
        }
        if (ack != null && !ack.isCompleted) {
            ack.completeExceptionally(error ?: AdbException("Stream closed while waiting for write ack"))
        }
        incoming.close()
        chunks.close()
        deliveryJob.cancel()
    }

    suspend fun read(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size): Int {
        if (length == 0) return 0
        return readMutex.withLock {
            while (currentPos >= currentChunk.size) {
                val result = chunks.receiveCatching()
                if (result.isClosed) {
                    val error = closedError
                    if (error != null) throw error
                    return@withLock -1
                }
                val data = result.getOrNull() ?: return@withLock -1
                if (data.isNotEmpty()) {
                    currentChunk = data
                    currentPos = 0
                }
            }
            val count = minOf(length, currentChunk.size - currentPos)
            System.arraycopy(currentChunk, currentPos, buffer, offset, count)
            currentPos += count
            count
        }
    }

    suspend fun readExact(count: Int): ByteArray {
        require(count >= 0)
        val result = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = read(result, offset, count - offset)
            if (read < 0) {
                throw AdbException("Stream $destination closed after $offset of $count bytes")
            }
            offset += read
        }
        return result
    }

    suspend fun readAll(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    suspend fun write(data: ByteArray) {
        writeMutex.withLock {
            var offset = 0
            while (offset < data.size) {
                val remote = awaitOpened()
                val size = minOf(connection.maxPayload(), data.size - offset)
                val chunk = data.copyOfRange(offset, offset + size)
                val ack = CompletableDeferred<Unit>()
                synchronized(ackLock) {
                    check(!remoteClosed) { "Stream is closed: $destination" }
                    pendingAck = ack
                }
                connection.sendPacket(AdbPacket(AdbConstants.A_WRTE, localId, remote, chunk))
                try {
                    withTimeout(WRITE_ACK_TIMEOUT_MS) { ack.await() }
                } finally {
                    synchronized(ackLock) {
                        if (pendingAck === ack) pendingAck = null
                    }
                }
                offset += size
            }
        }
    }

    suspend fun close() {
        val remote: Int?
        var shouldSendClose = false
        synchronized(stateLock) {
            if (localClosed) return
            localClosed = true
            remote = remoteId
            shouldSendClose = remote != null && !remoteClosed
        }
        connection.removeStream(localId)
        if (shouldSendClose && remote != null) {
            runCatching { connection.sendPacket(AdbPacket(AdbConstants.A_CLSE, localId, remote)) }
        }
        incoming.close()
        chunks.close()
        deliveryJob.cancel()
    }

    companion object {
        private const val OPEN_TIMEOUT_MS = 15_000L
        private const val WRITE_ACK_TIMEOUT_MS = 30_000L
        private const val CHANNEL_CAPACITY = 8
    }
}
