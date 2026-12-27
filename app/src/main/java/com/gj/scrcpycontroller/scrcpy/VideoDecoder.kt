package com.gj.scrcpycontroller.scrcpy

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Asynchronous H.264 MediaCodec decoder rendering into a SurfaceView surface.
 *
 * Callers only enqueue work; all MediaCodec access happens on a single worker
 * thread so the UI thread never waits on the decoder. When the surface or
 * encoder session is lost, the decoder recreates its codec and asks the
 * session for a fresh video stream (config + keyframe) instead of giving up.
 */
class VideoDecoder(
    private val requestVideoReset: () -> Unit = {},
    private val onError: (Throwable) -> Unit,
) {
    private sealed interface ControlEvent {
        data class SurfaceChanged(val surface: Surface?) : ControlEvent
        data object Release : ControlEvent
        data object Close : ControlEvent
    }

    private sealed interface Input {
        data class VideoSize(val width: Int, val height: Int) : Input
        data class Packet(val packet: VideoPacket) : Input
    }

    private data class VideoPacket(
        val data: ByteArray,
        val ptsUs: Long,
        val isConfig: Boolean,
        val isKeyFrame: Boolean,
    )

    private val controlEvents = LinkedBlockingQueue<ControlEvent>()
    private val inputs = ArrayBlockingQueue<Input>(MAX_QUEUED_INPUTS)
    private val workerLock = Any()
    private var worker: Thread? = null

    @Volatile
    private var closed = false

    @Volatile
    private var acceptingPackets = true

    @Volatile
    private var currentCodecName: String? = null

    val codecName: String? get() = currentCodecName

    val queueDepth: Int get() = inputs.size

    fun setSurface(surface: Surface?) {
        if (closed) return
        // A new session starts by calling setSurface(), so re-enable packet intake.
        acceptingPackets = true
        startWorker()
        controlEvents.offer(ControlEvent.SurfaceChanged(surface))
    }

    fun setVideoSize(newWidth: Int, newHeight: Int) {
        if (newWidth <= 0 || newHeight <= 0 || closed || !acceptingPackets) return
        startWorker()
        val size = Input.VideoSize(newWidth, newHeight)
        // Keep the size change in the same FIFO as packets: new-stream
        // config/keyframe packets queued right after it must not be dropped.
        while (!closed && acceptingPackets) {
            if (inputs.offer(size, QUEUE_OFFER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return
        }
    }

    fun queue(data: ByteArray, ptsUs: Long, isConfig: Boolean, isKeyFrame: Boolean = false) {
        if (closed || !acceptingPackets) return
        startWorker()
        val input = Input.Packet(VideoPacket(data, ptsUs, isConfig, isKeyFrame))
        while (!closed && acceptingPackets) {
            if (inputs.offer(input, QUEUE_OFFER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return
        }
    }

    fun release() {
        acceptingPackets = false
        inputs.clear()
        val running = synchronized(workerLock) { worker?.isAlive == true }
        if (!closed && running) {
            controlEvents.offer(ControlEvent.Release)
        }
    }

    fun close() {
        closed = true
        acceptingPackets = false
        inputs.clear()
        val running = synchronized(workerLock) { worker?.isAlive == true }
        if (running) {
            controlEvents.offer(ControlEvent.Close)
        }
    }

    private fun startWorker() {
        if (closed) return
        synchronized(workerLock) {
            if (worker?.isAlive == true) return
            worker = Thread({ runWorker() }, "scrcpy-video-decoder").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun runWorker() {
        var codec: MediaCodec? = null
        var surface: Surface? = null
        var width = 0
        var height = 0
        var awaitingKeyFrame = true
        var droppedMedia = false
        var deferred: Input? = null
        var consecutiveFailures = 0
        var retryAtMs = 0L
        var fatalReported = false
        var lastResetRequestMs = 0L
        val bufferInfo = MediaCodec.BufferInfo()

        fun stopCodec() {
            val active = codec ?: return
            codec = null
            currentCodecName = null
            runCatching { active.stop() }
            runCatching { active.release() }
        }

        fun drainOutput() {
            val active = codec ?: return
            while (true) {
                val index = active.dequeueOutputBuffer(bufferInfo, 0L)
                when {
                    index >= 0 -> {
                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val rendered = !isConfig && bufferInfo.size > 0
                        active.releaseOutputBuffer(index, !isConfig)
                        if (rendered) {
                            consecutiveFailures = 0
                            fatalReported = false
                        }
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ||
                        index == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    else -> return
                }
            }
        }

        fun startCodec() {
            stopCodec()
            deferred = null
            awaitingKeyFrame = true
            val targetSurface = surface ?: return
            if (width <= 0 || height <= 0) return
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            }
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                decoder.configure(format, targetSurface, null, 0)
                decoder.start()
            } catch (t: Throwable) {
                runCatching { decoder.release() }
                throw t
            }
            codec = decoder
            currentCodecName = runCatching { decoder.name }.getOrNull()
        }

        fun requestReset() {
            val now = SystemClock.uptimeMillis()
            if (now - lastResetRequestMs < RESET_REQUEST_THROTTLE_MS) return
            lastResetRequestMs = now
            runCatching { requestVideoReset() }
                .onFailure { Log.w(TAG, "Video reset callback failed", it) }
        }

        fun handleCodecFailure(error: Throwable) {
            stopCodec()
            deferred = null
            awaitingKeyFrame = true
            droppedMedia = true
            consecutiveFailures++
            if (consecutiveFailures > MAX_CONSECUTIVE_FAILURES) {
                if (!fatalReported) {
                    fatalReported = true
                    runCatching { onError(error) }
                }
                retryAtMs = 0L
            } else {
                retryAtMs = SystemClock.uptimeMillis() + CODEC_RETRY_DELAY_MS
                Log.w(TAG, "Decoder failure $consecutiveFailures, recovering", error)
            }
        }

        fun enqueue(active: MediaCodec, packet: VideoPacket): Boolean {
            var attempts = 0
            while (attempts < INPUT_DEQUEUE_ATTEMPTS) {
                drainOutput()
                val inputIndex = active.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (inputIndex >= 0) {
                    val buffer = active.getInputBuffer(inputIndex)
                        ?: throw IllegalStateException("Decoder returned a null input buffer")
                    if (packet.data.size > buffer.capacity()) {
                        throw IllegalStateException(
                            "Video packet too large: ${packet.data.size} > ${buffer.capacity()}",
                        )
                    }
                    buffer.clear()
                    buffer.put(packet.data)
                    val flags = if (packet.isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                    active.queueInputBuffer(inputIndex, 0, packet.data.size, packet.ptsUs, flags)
                    return true
                }
                attempts++
            }
            return false
        }

        fun feedPacket(packet: VideoPacket) {
            val active = codec
            if (active == null) {
                // Dropped until a new surface/session arrives. Marking this makes
                // the next surface attach request a fresh keyframe stream.
                droppedMedia = true
                return
            }
            if (awaitingKeyFrame) {
                if (packet.isConfig) {
                    if (!enqueue(active, packet)) deferred = Input.Packet(packet)
                    return
                }
                if (!packet.isKeyFrame) {
                    droppedMedia = true
                    // Ask for a fresh config + keyframe instead of waiting for
                    // the encoder's periodic I-frame interval.
                    requestReset()
                    return
                }
                if (enqueue(active, packet)) {
                    awaitingKeyFrame = false
                } else {
                    deferred = Input.Packet(packet)
                }
                return
            }
            if (!enqueue(active, packet)) {
                deferred = Input.Packet(packet)
            }
        }

        fun dropQueuedPackets(): Boolean {
            val kept = ArrayList<Input>()
            var dropped = false
            while (true) {
                val item = inputs.poll() ?: break
                if (item is Input.VideoSize) {
                    kept += item
                } else {
                    dropped = true
                }
            }
            for (item in kept) inputs.offer(item)
            return dropped
        }

        fun startCodecAfterChange() {
            startCodec()
            if (codec != null && droppedMedia) {
                droppedMedia = false
                requestReset()
            }
        }

        fun processInput(input: Input) {
            when (input) {
                is Input.VideoSize -> {
                    width = input.width
                    height = input.height
                    stopCodec()
                    deferred = null
                    awaitingKeyFrame = true
                    if (fatalReported) {
                        // A brand new encoder session gets a fresh recovery budget.
                        consecutiveFailures = 0
                        fatalReported = false
                    }
                    retryAtMs = 0L
                    startCodecAfterChange()
                }
                is Input.Packet -> feedPacket(input.packet)
            }
        }

        fun processControl(event: ControlEvent) {
            when (event) {
                is ControlEvent.SurfaceChanged -> {
                    if (surface === event.surface) return
                    surface = event.surface
                    stopCodec()
                    deferred = null
                    // Keep VideoSize markers: the surface is often created right
                    // after onVideoSize, before the worker processed the size.
                    val droppedPackets = dropQueuedPackets()
                    awaitingKeyFrame = true
                    lastResetRequestMs = 0L
                    if (event.surface == null) {
                        if (width > 0 && height > 0 || droppedPackets) droppedMedia = true
                    } else if (width > 0 && height > 0) {
                        if (droppedPackets) droppedMedia = true
                        startCodecAfterChange()
                    } else if (droppedPackets) {
                        droppedMedia = true
                    }
                }
                ControlEvent.Release -> {
                    surface = null
                    width = 0
                    height = 0
                    stopCodec()
                    deferred = null
                    inputs.clear()
                    awaitingKeyFrame = true
                    droppedMedia = false
                    consecutiveFailures = 0
                    retryAtMs = 0L
                    fatalReported = false
                }
                ControlEvent.Close -> {
                    surface = null
                    width = 0
                    height = 0
                    stopCodec()
                    deferred = null
                    inputs.clear()
                }
            }
        }

        try {
            while (!closed) {
                var didWork = false
                while (!closed) {
                    val control = controlEvents.poll() ?: break
                    try {
                        processControl(control)
                    } catch (t: Throwable) {
                        handleCodecFailure(t)
                    }
                    didWork = true
                    if (control is ControlEvent.Close) break
                }
                if (closed) break

                if (retryAtMs != 0L && SystemClock.uptimeMillis() >= retryAtMs) {
                    retryAtMs = 0L
                    if (surface != null && width > 0 && height > 0) {
                        try {
                            startCodec()
                            droppedMedia = false
                            requestReset()
                        } catch (t: Throwable) {
                            handleCodecFailure(t)
                        }
                    }
                    didWork = true
                }

                val pending = deferred
                if (pending != null) {
                    deferred = null
                    try {
                        processInput(pending)
                        didWork = true
                    } catch (t: Throwable) {
                        handleCodecFailure(t)
                    }
                }

                try {
                    drainOutput()
                } catch (t: Throwable) {
                    handleCodecFailure(t)
                }

                if (deferred == null && controlEvents.isEmpty()) {
                    val input = inputs.poll(
                        if (didWork) 0L else IDLE_POLL_MS,
                        TimeUnit.MILLISECONDS,
                    )
                    if (input != null) {
                        try {
                            processInput(input)
                        } catch (t: Throwable) {
                            handleCodecFailure(t)
                        }
                    }
                } else if (deferred != null && !didWork) {
                    // No input buffer yet: yield briefly so control events and
                    // output draining still make progress.
                    Thread.sleep(1L)
                }
            }
        } finally {
            stopCodec()
        }
    }

    companion object {
        private const val TAG = "VideoDecoder"
        private const val MAX_QUEUED_INPUTS = 64
        private const val QUEUE_OFFER_TIMEOUT_MS = 20L
        private const val INPUT_DEQUEUE_ATTEMPTS = 8
        private const val INPUT_TIMEOUT_US = 5_000L
        private const val IDLE_POLL_MS = 5L
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val CODEC_RETRY_DELAY_MS = 400L
        private const val RESET_REQUEST_THROTTLE_MS = 300L
    }
}
