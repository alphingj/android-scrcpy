package com.gj.scrcpycontroller.scrcpy

import java.nio.ByteBuffer
import java.util.Locale

/** Pinned scrcpy server configuration. */
data class ScrcpyConfig(
    val maxSize: Int = 1280,
    val videoBitRate: Int = 4_000_000,
    val audio: Boolean = false,
    val audioBitRate: Int = 128_000,
    val stayAwake: Boolean = true,
)

/** Wire protocol constants and parsing for the pinned scrcpy server v5.2. */
object ScrcpyProtocol {
    const val SERVER_VERSION = "5.2"
    const val SERVER_SHA256 = "24c077cb675b72adfa759e9d46a561585201a999fba172e196de85c71aae7e56"
    const val SERVER_PATH = "/data/local/tmp/scrcpy-server.jar"
    const val SERVER_MAIN = "com.genymobile.scrcpy.Server"
    const val SOCKET_PREFIX = "scrcpy_"

    const val CODEC_ID_H264 = 0x68323634 // "h264"
    const val CODEC_ID_RAW = 0x00726177 // "\0raw"

    const val PACKET_FLAG_SESSION = Long.MIN_VALUE // 1L << 63
    const val PACKET_FLAG_CONFIG = 1L shl 62
    const val PACKET_FLAG_KEY_FRAME = 1L shl 61
    const val PACKET_PTS_MASK = PACKET_FLAG_KEY_FRAME - 1L

    const val DEVICE_NAME_LENGTH = 64
    const val PACKET_HEADER_SIZE = 12
    const val SESSION_HEADER_SIZE = 12
    const val MAX_PACKET_SIZE = 64 * 1024 * 1024

    fun socketName(scid: Int): String =
        SOCKET_PREFIX + String.format(Locale.US, "%08x", scid)

    /**
     * Each session uses its own jar path because scrcpy-server's cleanup child
     * deletes the jar path it was started with when the previous session ends.
     * Reusing one path lets an old cleanup delete the next session's jar while
     * it is still loading.
     */
    fun serverPath(scid: Int): String =
        "/data/local/tmp/scrcpy-server-" + String.format(Locale.US, "%08x", scid) + ".jar"

    /**
     * Server arguments match the pinned scrcpy v5.2 Options.parse(). The first
     * positional argument is the exact server version.
     */
    fun buildServerCommand(
        scid: Int,
        config: ScrcpyConfig,
        serverPath: String = SERVER_PATH,
    ): String {
        val args = mutableListOf(
            "CLASSPATH=$serverPath",
            "app_process",
            "/",
            SERVER_MAIN,
            SERVER_VERSION,
            "scid=" + String.format(Locale.US, "%08x", scid),
            "log_level=warn",
            "video=true",
            "video_codec=h264",
            "audio=${config.audio}",
            "tunnel_forward=true",
            "control=true",
            "send_dummy_byte=true",
            "send_device_meta=true",
            "send_frame_meta=true",
            "send_stream_meta=true",
            "stay_awake=${config.stayAwake}",
            "clipboard_autosync=true",
        )
        if (config.audio) {
            args += "audio_codec=raw"
            args += "audio_bit_rate=${config.audioBitRate}"
        }
        if (config.maxSize > 0) {
            args += "max_size=${config.maxSize}"
        }
        if (config.videoBitRate > 0) {
            args += "video_bit_rate=${config.videoBitRate}"
        }
        return args.joinToString(" ")
    }

    sealed interface StreamHeader {
        data class Session(
            val width: Int,
            val height: Int,
            val clientResized: Boolean,
        ) : StreamHeader

        data class Media(
            val ptsUs: Long,
            val size: Int,
            val isConfig: Boolean,
            val isKeyFrame: Boolean,
        ) : StreamHeader
    }

    fun parseStreamHeader(bytes: ByteArray): StreamHeader {
        require(bytes.size >= PACKET_HEADER_SIZE) { "Short stream header: ${bytes.size}" }
        if ((bytes[0].toInt() and 0x80) != 0) {
            val buffer = ByteBuffer.wrap(bytes)
            val flags = buffer.int
            val width = buffer.int
            val height = buffer.int
            require(width > 0 && height > 0) { "Invalid video session size: ${width}x$height" }
            return StreamHeader.Session(
                width = width,
                height = height,
                clientResized = (flags and 1) != 0,
            )
        }
        val buffer = ByteBuffer.wrap(bytes)
        val ptsFlags = buffer.long
        val size = buffer.int
        require(size in 1..MAX_PACKET_SIZE) { "Invalid stream packet size: $size" }
        return StreamHeader.Media(
            ptsUs = ptsFlags and PACKET_PTS_MASK,
            size = size,
            isConfig = (ptsFlags and PACKET_FLAG_CONFIG) != 0L,
            isKeyFrame = (ptsFlags and PACKET_FLAG_KEY_FRAME) != 0L,
        )
    }

    fun codecId(bytes: ByteArray): Int {
        require(bytes.size == 4) { "Codec id must be 4 bytes" }
        return ByteBuffer.wrap(bytes).int
    }

    fun codecName(id: Int): String = when (id) {
        CODEC_ID_H264 -> "h264"
        CODEC_ID_RAW -> "raw"
        0 -> "disabled"
        1 -> "configuration error"
        else -> "0x%08x".format(Locale.US, id)
    }
}
