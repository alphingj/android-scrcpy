package com.gj.scrcpy.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AdbPacketTest {
    @Test
    fun encodeHeaderMatchesLittleEndianWireLayout() {
        val packet = AdbPacket(
            command = AdbConstants.A_CNXN,
            arg0 = 0x01000001,
            arg1 = 0x00040000,
            payload = "host::".toByteArray(),
        )
        val header = packet.encodeHeader()
        assertEquals(24, header.size)

        // command bytes are "CNXN"
        assertEquals('C'.code, header[0].toInt())
        assertEquals('N'.code, header[1].toInt())
        assertEquals('X'.code, header[2].toInt())
        assertEquals('N'.code, header[3].toInt())

        val parsed = AdbPacket.parseHeader(header)
        assertEquals(AdbConstants.A_CNXN, parsed.command)
        assertEquals(0x01000001, parsed.arg0)
        assertEquals(0x00040000, parsed.arg1)
        assertEquals(6, parsed.dataLength)
        assertEquals(AdbPacket.checksum("host::".toByteArray()), parsed.dataChecksum)
        assertEquals(AdbConstants.A_CNXN.inv(), parsed.magic)
    }

    @Test
    fun encodeHeaderSeparatesPayloadLengthFromPayload() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val header = AdbPacket(AdbConstants.A_WRTE, 1, 2, payload).encodeHeader()
        val parsed = AdbPacket.parseHeader(header)
        assertEquals(5, parsed.dataLength)
        assertEquals(15, parsed.dataChecksum)
    }

    @Test
    fun parseHeaderRejectsBadMagic() {
        val header = AdbPacket(AdbConstants.A_OKAY, 1, 2).encodeHeader()
        header[23] = (header[23].toInt() xor 0xFF).toByte()
        val error = assertThrows(AdbProtocolException::class.java) {
            AdbPacket.parseHeader(header)
        }
        assertEquals(true, error.message!!.contains("magic"))
    }

    @Test
    fun encodeAndDecodeAuthConstants() {
        val header = AdbPacket(AdbConstants.A_AUTH, AdbConstants.AUTH_TOKEN, 0, ByteArray(20)).encodeHeader()
        assertEquals('A'.code, header[0].toInt())
        assertEquals('U'.code, header[1].toInt())
        assertEquals('T'.code, header[2].toInt())
        assertEquals('H'.code, header[3].toInt())
        assertEquals(20, AdbPacket.parseHeader(header).dataLength)
    }

    @Test
    fun syncSendV1EncodesHeadersAndChunks() {
        val data = ByteArray(10) { it.toByte() }
        val encoded = AdbSync.encodeSendV1("/data/local/tmp/a.bin", data, mode = 33188, mtime = 0x11223344, chunkSize = 4)

        val expected = byteArrayOf(
            'S'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(),
            27, 0, 0, 0,
        ) + "/data/local/tmp/a.bin,33188".toByteArray() + byteArrayOf(
            'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte(),
            4, 0, 0, 0, 0, 1, 2, 3,
            'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte(),
            4, 0, 0, 0, 4, 5, 6, 7,
            'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte(),
            2, 0, 0, 0, 8, 9,
            'D'.code.toByte(), 'O'.code.toByte(), 'N'.code.toByte(), 'E'.code.toByte(),
            0x44, 0x33, 0x22, 0x11,
        )
        assertArrayEquals(expected, encoded)
    }
}
