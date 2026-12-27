package com.gj.scrcpycontroller.scrcpy

import com.gj.scrcpy.adb.AdbConnection
import com.gj.scrcpy.adb.AdbException
import com.gj.scrcpy.adb.AdbStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * One scrcpy-server v5.2 session over an existing ADB connection.
 *
 * Protocol flow (tunnel_forward=true):
 *  - push the server jar to a per-session path in /data/local/tmp through sync
 *  - start `CLASSPATH=... app_process / com.genymobile.scrcpy.Server 5.2 ...`
 *  - open localabstract:scrcpy_<scid> sockets in order: video, [audio], control
 *  - video starts with dummy byte, 64-byte device name, 4-byte codec id,
 *    12-byte session metadata, then frame headers + H.264 packets
 */
class ScrcpySession(
    private val connection: AdbConnection,
    private val serverBytes: ByteArray,
    private val config: ScrcpyConfig,
    private val scope: CoroutineScope,
    private val listener: Listener,
) {
    interface Listener {
        fun onVideoSize(width: Int, height: Int)
        fun onVideoPacket(data: ByteArray, ptsUs: Long, isConfig: Boolean, isKeyFrame: Boolean)
        fun onAudioPacket(pcm: ByteArray)
        fun onAudioDisabled()
        fun onClipboard(text: String)
        fun onClipboardAck(sequence: Long) {}
        fun onSessionEnded(error: Throwable?)
    }

    private val scid = (System.nanoTime() and 0x7FFFFFFF).toInt().let {
        if (it == 0) 1 else it
    }
    private val socketName = ScrcpyProtocol.socketName(scid)
    private val lifecycleLock = Any()
    private val streams = mutableListOf<AdbStream>()
    private val jobs = mutableListOf<Job>()
    private val controlMutex = Mutex()
    private val controlReady = CompletableDeferred<AdbStream>()
    private val stopping = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private val logLock = Any()
    private val serverLog = StringBuilder()
    private val videoBytes = AtomicLong(0)
    private val videoFrames = AtomicLong(0)

    @Volatile
    private var serverExitMessage: String? = null

    @Volatile
    private var displayPowerOff = false

    suspend fun start() = withContext(Dispatchers.IO) {
        try {
            ensureNotStopping()
            val now = (System.currentTimeMillis() / 1000).toInt()
            val serverPath = ScrcpyProtocol.serverPath(scid)
            connection.push(serverPath, serverBytes, mtime = now)
            ensureNotStopping()

            val command = ScrcpyProtocol.buildServerCommand(scid, config, serverPath)
            val shell = connection.openStream("shell:$command")
            trackStream(shell)
            launchTracked { readServerLog(shell) }

            val video = openServerStream(requireServer = true)
            trackStream(video)
            val audio = if (config.audio) {
                openServerStream(requireServer = true).also { trackStream(it) }
            } else {
                null
            }
            val control = openServerStream(requireServer = true)
            trackStream(control)
            ensureNotStopping()

            // The video socket receives dummy byte, device name, then codec id.
            val headerRead = withTimeoutOrNull(VIDEO_HEADER_TIMEOUT_MS) {
                video.readExact(1)
                val deviceNameBytes = video.readExact(ScrcpyProtocol.DEVICE_NAME_LENGTH)
                val deviceName = String(deviceNameBytes, Charsets.UTF_8).trimEnd('\u0000').trim()
                val codecBytes = video.readExact(4)
                val codecId = ScrcpyProtocol.codecId(codecBytes)
                if (codecId != ScrcpyProtocol.CODEC_ID_H264) {
                    throw AdbException(
                        "Video stream disabled or unsupported codec: ${ScrcpyProtocol.codecName(codecId)}",
                    )
                }
                if (deviceName.isEmpty()) {
                    // Device name is informational only.
                }
                true
            }
            if (headerRead == null) {
                throw AdbException("Timed out waiting for video stream header from server.")
            }
            ensureNotStopping()

            launchTracked { readVideo(video) }
            if (audio != null) {
                launchTracked { readAudio(audio) }
            }
            launchTracked { readControl(control) }
            ensureNotStopping()
            controlReady.complete(control)
        } catch (t: Throwable) {
            withContext(NonCancellable) { cleanupAfterStartFailure() }
            throw t
        }
    }

    suspend fun sendControl(message: ByteArray) {
        val stream = awaitControlStream()
        controlMutex.withLock {
            if (stopping.get()) throw AdbException("Session stopped")
            stream.write(message)
            updateDisplayPowerState(message)
        }
    }

    private fun updateDisplayPowerState(message: ByteArray) {
        if (message.size >= 2 &&
            (message[0].toInt() and 0xFF) == ControlMessages.TYPE_SET_DISPLAY_POWER
        ) {
            displayPowerOff = (message[1].toInt() and 0xFF) == 0
        }
    }

    private suspend fun tryRestoreDisplay(timeoutMs: Long): Boolean {
        if (!controlReady.isCompleted) return false
        val control = runCatching { controlReady.await() }.getOrNull() ?: return false
        val result = runCatching {
            withTimeoutOrNull(timeoutMs) {
                controlMutex.withLock {
                    control.write(ControlMessages.setDisplayPower(true))
                }
            }
        }
        val restored = result.getOrNull() != null
        if (restored) displayPowerOff = false
        return restored
    }

    suspend fun sendKey(keycode: Int) {
        val stream = awaitControlStream()
        controlMutex.withLock {
            if (stopping.get()) throw AdbException("Session stopped")
            stream.write(ControlMessages.injectKeycode(ControlMessages.ACTION_DOWN, keycode))
            stream.write(ControlMessages.injectKeycode(ControlMessages.ACTION_UP, keycode))
        }
    }

    suspend fun sendText(text: String) {
        for (chunk in ControlMessages.injectTextChunks(text)) {
            sendControl(chunk)
        }
    }

    fun videoStats(): VideoStats = VideoStats(videoBytes.get(), videoFrames.get())

    suspend fun stop(restoreDisplay: Boolean = false) {
        if (!stopping.compareAndSet(false, true)) return
        withContext(NonCancellable) {
            if ((restoreDisplay || displayPowerOff) && !ended.get()) {
                tryRestoreDisplay(DISPLAY_RESTORE_TIMEOUT_MS)
            }
            completeControlReady(AdbException("Session stopped"))
            val (streamsToClose, jobsToCancel) = takeResources()
            for (job in jobsToCancel) job.cancel()
            for (stream in streamsToClose) {
                runCatching { stream.close() }
            }
        }
    }

    private suspend fun ensureNotStopping() {
        serverExitMessage?.let { throw AdbException(it) }
        if (stopping.get() || ended.get()) throw AdbException("Session stopped")
    }

    private suspend fun awaitControlStream(): AdbStream {
        if (stopping.get()) throw AdbException("Session stopped")
        val stream = controlReady.await()
        if (stopping.get()) throw AdbException("Session stopped")
        return stream
    }

    private fun trackStream(stream: AdbStream) {
        val closeNow = synchronized(lifecycleLock) {
            if (stopping.get() || ended.get()) {
                true
            } else {
                streams += stream
                false
            }
        }
        if (closeNow) {
            scope.launch(Dispatchers.IO + NonCancellable) {
                runCatching { stream.close() }
            }
            throw AdbException("Session stopped")
        }
    }

    private fun launchTracked(block: suspend () -> Unit) {
        val job = scope.launch(Dispatchers.IO) { block() }
        val cancelNow = synchronized(lifecycleLock) {
            if (stopping.get() || ended.get()) {
                true
            } else {
                jobs += job
                false
            }
        }
        if (cancelNow) job.cancel()
    }

    private fun takeResources(): Pair<List<AdbStream>, List<Job>> = synchronized(lifecycleLock) {
        val takenStreams = streams.toList()
        val takenJobs = jobs.toList()
        streams.clear()
        jobs.clear()
        takenStreams to takenJobs
    }

    private fun completeControlReady(error: Throwable) {
        if (!controlReady.isCompleted) controlReady.completeExceptionally(error)
    }

    private suspend fun cleanupAfterStartFailure() {
        stopping.set(true)
        completeControlReady(AdbException("Session stopped before it was ready"))
        val (streamsToClose, jobsToCancel) = takeResources()
        for (job in jobsToCancel) job.cancel()
        for (stream in streamsToClose) {
            runCatching { stream.close() }
        }
    }

    private suspend fun openServerStream(requireServer: Boolean): AdbStream {
        val deadline = System.currentTimeMillis() + OPEN_TIMEOUT_MS
        var lastError: Throwable? = null
        while (System.currentTimeMillis() < deadline) {
            serverExitMessage?.let { throw AdbException(it) }
            if (stopping.get()) throw AdbException("Session stopped")
            try {
                return connection.openStream("localabstract:$socketName")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                lastError = t
                delay(OPEN_RETRY_DELAY_MS)
            }
        }
        val detail = serverExitMessage ?: lastError?.message
        throw AdbException(
            if (requireServer) "Could not connect to scrcpy server" + (detail?.let { ": $it" } ?: "")
            else "Could not open scrcpy stream",
            lastError,
        )
    }

    private suspend fun readServerLog(stream: AdbStream) {
        val buffer = ByteArray(4096)
        try {
            while (!stopping.get()) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    synchronized(logLock) {
                        serverLog.append(String(buffer, 0, read, Charsets.UTF_8))
                        if (serverLog.length > 8192) {
                            serverLog.delete(0, serverLog.length - 8192)
                        }
                    }
                }
            }
            if (!stopping.get()) {
                val tail = synchronized(logLock) { serverLog.toString().trim() }
                val message = buildString {
                    append("scrcpy server exited")
                    if (tail.isNotEmpty()) {
                        append(": ")
                        append(tail.lineSequence().toList().takeLast(6).joinToString(" | "))
                    }
                }
                serverExitMessage = message
                endSession(AdbException(message))
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (!stopping.get()) {
                serverExitMessage = "scrcpy server log stream failed: ${t.message}"
                endSession(t)
            }
        }
    }

    private suspend fun readVideo(stream: AdbStream) {
        try {
            while (!stopping.get()) {
                val header = ScrcpyProtocol.parseStreamHeader(
                    stream.readExact(ScrcpyProtocol.PACKET_HEADER_SIZE),
                )
                when (header) {
                    is ScrcpyProtocol.StreamHeader.Session -> {
                        listener.onVideoSize(header.width, header.height)
                    }
                    is ScrcpyProtocol.StreamHeader.Media -> {
                        val data = stream.readExact(header.size)
                        videoBytes.addAndGet(header.size.toLong())
                        if (!header.isConfig) videoFrames.incrementAndGet()
                        listener.onVideoPacket(data, header.ptsUs, header.isConfig, header.isKeyFrame)
                    }
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (!stopping.get()) endSession(t)
        }
    }

    private suspend fun readAudio(stream: AdbStream) {
        try {
            val codecId = ScrcpyProtocol.codecId(stream.readExact(4))
            if (codecId == 0) {
                listener.onAudioDisabled()
                return
            }
            if (codecId == 1) {
                // Target refused audio capture (for example Android < 11 or
                // capture policy). Keep video running without audio.
                listener.onAudioDisabled()
                return
            }
            if (codecId != ScrcpyProtocol.CODEC_ID_RAW) {
                listener.onAudioDisabled()
                return
            }
            while (!stopping.get()) {
                val header = ScrcpyProtocol.parseStreamHeader(
                    stream.readExact(ScrcpyProtocol.PACKET_HEADER_SIZE),
                )
                if (header is ScrcpyProtocol.StreamHeader.Session) continue
                val media = header as ScrcpyProtocol.StreamHeader.Media
                val pcm = stream.readExact(media.size)
                listener.onAudioPacket(pcm)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (!stopping.get()) listener.onAudioDisabled()
        }
    }

    private suspend fun readControl(stream: AdbStream) {
        try {
            while (!stopping.get()) {
                val type = stream.readExact(1)[0].toInt() and 0xFF
                when (type) {
                    DeviceMessageCodec.TYPE_CLIPBOARD -> {
                        val length = ByteBuffer.wrap(stream.readExact(4)).int
                        if (length < 0 || length > DeviceMessageCodec.MAX_SIZE) {
                            throw AdbException("Invalid clipboard length: $length")
                        }
                        val text = String(stream.readExact(length), Charsets.UTF_8)
                        listener.onClipboard(text)
                    }
                    DeviceMessageCodec.TYPE_ACK_CLIPBOARD -> {
                        val sequence = ByteBuffer.wrap(stream.readExact(8)).long
                        listener.onClipboardAck(sequence)
                    }
                    DeviceMessageCodec.TYPE_UHID_OUTPUT -> {
                        val header = stream.readExact(4)
                        val size = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                        stream.readExact(size)
                    }
                    else -> throw AdbException("Unknown device message type: $type")
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            if (!stopping.get()) endSession(t)
        }
    }

    private suspend fun endSession(error: Throwable) {
        if (stopping.get()) return
        if (!ended.compareAndSet(false, true)) return
        stopping.set(true)
        val (streamsToClose, jobsToCancel) = takeResources()
        withContext(NonCancellable) {
            // Restore the target display before streams close so an unexpected
            // failure cannot leave the phone's screen switched off.
            if (displayPowerOff) {
                tryRestoreDisplay(DISPLAY_RESTORE_TIMEOUT_MS)
            }
            completeControlReady(error)
            for (stream in streamsToClose) {
                runCatching { stream.close() }
            }
            for (job in jobsToCancel) {
                job.cancel()
            }
        }
        runCatching { listener.onSessionEnded(error) }
    }

    companion object {
        private const val OPEN_TIMEOUT_MS = 8_000L
        private const val OPEN_RETRY_DELAY_MS = 100L
        private const val VIDEO_HEADER_TIMEOUT_MS = 10_000L
        private const val DISPLAY_RESTORE_TIMEOUT_MS = 1_500L
    }
}
