package com.gj.scrcpycontroller.scrcpy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class ScrcpyProtocolTest {
    @Test
    fun socketNameMatchesScrcpyScidFormat() {
        assertEquals("scrcpy_00000001", ScrcpyProtocol.socketName(1))
        assertEquals("scrcpy_00abcdef", ScrcpyProtocol.socketName(0xABCDEF))
    }

    @Test
    fun perSessionServerPathIsUnique() {
        assertEquals("/data/local/tmp/scrcpy-server-00000001.jar", ScrcpyProtocol.serverPath(1))
        assertTrue(ScrcpyProtocol.serverPath(1) != ScrcpyProtocol.serverPath(2))
    }

    @Test
    fun serverCommandUsesPinnedVersionAndConfiguredOptions() {
        val command = ScrcpyProtocol.buildServerCommand(
            0x1234,
            ScrcpyConfig(maxSize = 1280, videoBitRate = 4_000_000, audio = false, stayAwake = true),
        )
        assertTrue(command.startsWith("CLASSPATH=/data/local/tmp/scrcpy-server.jar app_process / com.genymobile.scrcpy.Server 5.2 "))
        assertTrue(command.contains(" scid=00001234"))
        assertTrue(command.contains(" tunnel_forward=true"))
        assertTrue(command.contains(" video=true"))
        assertTrue(command.contains(" video_codec=h264"))
        assertTrue(command.contains(" audio=false"))
        assertTrue(command.contains(" max_size=1280"))
        assertTrue(command.contains(" video_bit_rate=4000000"))
        assertFalse(command.contains("audio_codec"))

        val withAudio = ScrcpyProtocol.buildServerCommand(
            1,
            ScrcpyConfig(maxSize = 1920, videoBitRate = 8_000_000, audio = true, audioBitRate = 128_000),
        )
        assertTrue(withAudio.contains(" audio=true"))
        assertTrue(withAudio.contains(" audio_codec=raw"))
        assertTrue(withAudio.contains(" audio_bit_rate=128000"))
        assertTrue(withAudio.contains(" max_size=1920"))
    }

    @Test
    fun parsesVideoSessionHeader() {
        val bytes = ByteBuffer.allocate(12)
            .putInt(0x80000001.toInt())
            .putInt(1080)
            .putInt(2400)
            .array()
        val header = ScrcpyProtocol.parseStreamHeader(bytes)
        assertEquals(ScrcpyProtocol.StreamHeader.Session(1080, 2400, clientResized = true), header)
    }

    @Test
    fun parsesMediaHeaderAndFlags() {
        val pts = 123_456L
        val keyFrame = ByteBuffer.allocate(12)
            .putLong(pts or ScrcpyProtocol.PACKET_FLAG_KEY_FRAME)
            .putInt(4096)
            .array()
        assertEquals(
            ScrcpyProtocol.StreamHeader.Media(
                ptsUs = pts,
                size = 4096,
                isConfig = false,
                isKeyFrame = true,
            ),
            ScrcpyProtocol.parseStreamHeader(keyFrame),
        )

        val config = ByteBuffer.allocate(12)
            .putLong(ScrcpyProtocol.PACKET_FLAG_CONFIG)
            .putInt(42)
            .array()
        assertEquals(
            ScrcpyProtocol.StreamHeader.Media(
                ptsUs = 0,
                size = 42,
                isConfig = true,
                isKeyFrame = false,
            ),
            ScrcpyProtocol.parseStreamHeader(config),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroSizeMediaPacket() {
        val bytes = ByteBuffer.allocate(12).putLong(0).putInt(0).array()
        ScrcpyProtocol.parseStreamHeader(bytes)
    }

    @Test
    fun decodesCodecIds() {
        assertEquals(ScrcpyProtocol.CODEC_ID_H264, ScrcpyProtocol.codecId("h264".toByteArray()))
        assertEquals(ScrcpyProtocol.CODEC_ID_RAW, ScrcpyProtocol.codecId(byteArrayOf(0, 'r'.code.toByte(), 'a'.code.toByte(), 'w'.code.toByte())))
        assertEquals(0, ScrcpyProtocol.codecId(byteArrayOf(0, 0, 0, 0)))
        assertEquals("disabled", ScrcpyProtocol.codecName(0))
        assertEquals("configuration error", ScrcpyProtocol.codecName(1))
    }
}
