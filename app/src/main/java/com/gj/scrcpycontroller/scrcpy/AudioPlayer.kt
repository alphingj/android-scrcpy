package com.gj.scrcpycontroller.scrcpy

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays the raw 48 kHz stereo 16-bit PCM stream sent by scrcpy-server when
 * audio_codec=raw. All AudioTrack calls run on one worker thread so the
 * audio reader and UI threads never block on playback or release.
 */
class AudioPlayer(private val onError: (Throwable) -> Unit) {
    private sealed interface Event {
        class Play(val pcm: ByteArray) : Event
        data object Release : Event
        data object Close : Event
    }

    private val events = ArrayBlockingQueue<Event>(MAX_QUEUED_EVENTS)
    private val workerLock = Any()
    private var worker: Thread? = null
    private val closed = AtomicBoolean(false)

    fun write(pcm: ByteArray) {
        if (closed.get() || pcm.isEmpty()) return
        startWorker()
        val play = Event.Play(pcm)
        while (!closed.get()) {
            if (events.offer(play)) return
            val dropped = events.poll() ?: continue
            if (dropped is Event.Play) continue
            // Keep lifecycle events intact and drop this audio chunk instead.
            offerLifecycle(dropped)
            return
        }
    }

    fun release() {
        if (closed.get() || !isWorkerRunning()) return
        events.removeIf { it is Event.Play }
        offerLifecycle(Event.Release)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        events.clear()
        if (isWorkerRunning()) {
            offerLifecycle(Event.Close)
        }
    }

    private fun offerLifecycle(event: Event) {
        var candidate = event
        while (true) {
            if (events.offer(candidate)) return
            val dropped = events.poll() ?: continue
            if (dropped is Event.Play) continue
            candidate = if (dropped is Event.Close || candidate is Event.Close) {
                Event.Close
            } else {
                Event.Release
            }
        }
    }

    private fun isWorkerRunning(): Boolean =
        synchronized(workerLock) { worker?.isAlive == true }

    private fun startWorker() {
        if (closed.get()) return
        synchronized(workerLock) {
            if (closed.get()) return
            if (worker?.isAlive == true) return
            worker = Thread({ runWorker() }, "scrcpy-audio-player").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun runWorker() {
        var track: AudioTrack? = null
        var failed = false

        fun releaseTrack() {
            val active = track ?: return
            track = null
            runCatching { active.pause() }
            runCatching { active.flush() }
            runCatching { active.stop() }
            runCatching { active.release() }
        }

        fun ensureTrack(): AudioTrack {
            track?.let { return it }
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            val player = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(minBuffer * 4)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (player.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { player.release() }
                throw IllegalStateException("AudioTrack could not be initialized")
            }
            player.play()
            track = player
            return player
        }

        try {
            while (!closed.get()) {
                val event = events.take()
                when (event) {
                    Event.Close -> return
                    Event.Release -> {
                        releaseTrack()
                        failed = false
                    }
                    is Event.Play -> {
                        if (failed) continue
                        try {
                            val player = ensureTrack()
                            var offset = 0
                            var released = false
                            while (offset < event.pcm.size) {
                                // Process a pending release between small slices so
                                // blocking writes cannot delay stop for long.
                                val next = events.peek()
                                if (next is Event.Release || next is Event.Close) {
                                    released = true
                                    break
                                }
                                val slice = minOf(WRITE_SLICE_BYTES, event.pcm.size - offset)
                                val written = player.write(event.pcm, offset, slice)
                                if (written <= 0) {
                                    throw IllegalStateException("AudioTrack.write failed: $written")
                                }
                                offset += written
                            }
                            if (released) continue
                        } catch (t: Throwable) {
                            releaseTrack()
                            failed = true
                            events.removeIf { it is Event.Play }
                            runCatching { onError(t) }
                        }
                    }
                }
            }
        } finally {
            releaseTrack()
        }
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        private const val WRITE_SLICE_BYTES = 4096
        private const val MAX_QUEUED_EVENTS = 32
    }
}
