package com.gj.scrcpy.adb

import java.nio.ByteBuffer
import java.nio.ByteOrder

object AdbConstants {
    const val A_SYNC = 0x434e5953
    const val A_CNXN = 0x4e584e43
    const val A_OPEN = 0x4e45504f
    const val A_OKAY = 0x59414b4f
    const val A_CLSE = 0x45534c43
    const val A_WRTE = 0x45545257
    const val A_AUTH = 0x48545541
    const val A_STLS = 0x534c5453

    const val A_STLS_VERSION = 0x01000000
    const val A_VERSION_SKIP_CHECKSUMS = 0x01000001
    const val A_VERSION = A_VERSION_SKIP_CHECKSUMS

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3

    const val HEADER_SIZE = 24
    const val MAX_PAYLOAD = 256 * 1024
    const val MAX_PAYLOAD_V1 = 4 * 1024
    const val TOKEN_SIZE = 20
}

data class AdbHeader(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val dataLength: Int,
    val dataChecksum: Int,
    val magic: Int,
)

class AdbProtocolException(message: String) : Exception(message)

data class AdbPacket(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val payload: ByteArray = ByteArray(0),
) {
    fun encodeHeader(): ByteArray {
        val buffer = ByteBuffer.allocate(AdbConstants.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(command)
        buffer.putInt(arg0)
        buffer.putInt(arg1)
        buffer.putInt(payload.size)
        buffer.putInt(checksum(payload))
        buffer.putInt(command.inv())
        return buffer.array()
    }

    companion object {
        fun checksum(payload: ByteArray): Int {
            var sum = 0
            for (byte in payload) {
                sum += byte.toInt() and 0xFF
            }
            return sum
        }

        fun parseHeader(bytes: ByteArray): AdbHeader {
            if (bytes.size < AdbConstants.HEADER_SIZE) {
                throw AdbProtocolException("Short ADB header: ${bytes.size} bytes")
            }
            val buffer = ByteBuffer.wrap(bytes, 0, AdbConstants.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            val command = buffer.int
            val arg0 = buffer.int
            val arg1 = buffer.int
            val dataLength = buffer.int
            val dataChecksum = buffer.int
            val magic = buffer.int
            if (magic != command.inv()) {
                throw AdbProtocolException(
                    "Bad ADB packet magic: command=0x${command.toUInt().toString(16)}, " +
                        "magic=0x${magic.toUInt().toString(16)}",
                )
            }
            if (dataLength < 0 || dataLength > AdbConstants.MAX_PAYLOAD * 2) {
                throw AdbProtocolException("Invalid ADB payload length: $dataLength")
            }
            return AdbHeader(command, arg0, arg1, dataLength, dataChecksum, magic)
        }
    }
}
