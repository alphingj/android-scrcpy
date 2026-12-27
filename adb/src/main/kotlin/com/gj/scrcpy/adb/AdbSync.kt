package com.gj.scrcpy.adb

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AdbSync {
    const val SYNC_DATA_MAX = 64 * 1024
    const val REGULAR_FILE_MODE_0644 = 33188 // S_IFREG | 0644

    const val ID_OKAY_STRING = "OKAY"
    const val ID_FAIL_STRING = "FAIL"

    private val ID_SEND_V1 = byteArrayOf('S'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())
    private val ID_DATA = byteArrayOf('D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte())
    private val ID_DONE = byteArrayOf('D'.code.toByte(), 'O'.code.toByte(), 'N'.code.toByte(), 'E'.code.toByte())
    private val ID_RECV = byteArrayOf('R'.code.toByte(), 'E'.code.toByte(), 'C'.code.toByte(), 'V'.code.toByte())
    private val ID_FAIL = byteArrayOf('F'.code.toByte(), 'A'.code.toByte(), 'I'.code.toByte(), 'L'.code.toByte())

    sealed interface RecvHeader {
        data class Data(val length: Int) : RecvHeader
        data object Done : RecvHeader
        data class Fail(val length: Int) : RecvHeader
    }

    sealed interface SendResponse {
        data object Okay : SendResponse
        data class Fail(val length: Int) : SendResponse
    }

    /** Builds the SEND header for a streaming push: "SEND" + len + "path,mode". */
    fun encodeSendHeader(
        remotePath: String,
        mode: Int = REGULAR_FILE_MODE_0644,
    ): ByteArray {
        val pathAndMode = "$remotePath,$mode".toByteArray(Charsets.UTF_8)
        require(pathAndMode.size <= 1024) { "ADB sync path is too long: ${pathAndMode.size} bytes" }
        val out = ByteArrayOutputStream()
        out.write(ID_SEND_V1)
        out.writeLeInt(pathAndMode.size)
        out.write(pathAndMode)
        return out.toByteArray()
    }

    /** Builds one streaming DATA chunk: "DATA" + length + bytes. */
    fun encodeDataChunk(data: ByteArray, offset: Int = 0, count: Int = data.size - offset): ByteArray {
        require(count in 1..SYNC_DATA_MAX) { "Invalid sync chunk size: $count" }
        require(offset >= 0 && offset + count <= data.size) { "Chunk out of bounds" }
        val out = ByteArrayOutputStream(count + 8)
        out.write(ID_DATA)
        out.writeLeInt(count)
        out.write(data, offset, count)
        return out.toByteArray()
    }

    /** Builds the DONE packet that ends a SEND stream. */
    fun encodeDone(mtime: Int = 0): ByteArray {
        val out = ByteArrayOutputStream(8)
        out.write(ID_DONE)
        out.writeLeInt(mtime)
        return out.toByteArray()
    }

    /** Parses the 8-byte response header after a SEND stream. */
    fun parseSendResponse(header: ByteArray): SendResponse {
        require(header.size == 8) { "Sync response header must be 8 bytes" }
        val id = String(header, 0, 4, Charsets.US_ASCII)
        val length = (header[4].toInt() and 0xFF) or
            ((header[5].toInt() and 0xFF) shl 8) or
            ((header[6].toInt() and 0xFF) shl 16) or
            ((header[7].toInt() and 0xFF) shl 24)
        return when (id) {
            "OKAY" -> SendResponse.Okay
            "FAIL" -> {
                require(length in 0..1024 * 1024) { "Invalid sync FAIL length: $length" }
                SendResponse.Fail(length)
            }
            else -> throw AdbException("Unexpected sync response: $id")
        }
    }

    /** Builds an ADB sync RECV request: "RECV" + little-endian path length + path. */
    fun encodeRecv(remotePath: String): ByteArray {
        val pathBytes = remotePath.toByteArray(Charsets.UTF_8)
        require(pathBytes.size in 1..1024) { "Invalid ADB sync path length: ${pathBytes.size}" }
        val out = ByteArrayOutputStream()
        out.write(ID_RECV)
        out.writeLeInt(pathBytes.size)
        out.write(pathBytes)
        return out.toByteArray()
    }

    /** Parses the 8-byte response header from a sync RECV stream. */
    fun parseRecvHeader(header: ByteArray): RecvHeader {
        require(header.size == 8) { "Sync response header must be 8 bytes" }
        val id = String(header, 0, 4, Charsets.US_ASCII)
        val length = (header[4].toInt() and 0xFF) or
            ((header[5].toInt() and 0xFF) shl 8) or
            ((header[6].toInt() and 0xFF) shl 16) or
            ((header[7].toInt() and 0xFF) shl 24)
        return when (id) {
            "DATA" -> {
                require(length in 1..SYNC_DATA_MAX) { "Invalid sync DATA length: $length" }
                RecvHeader.Data(length)
            }
            "DONE" -> RecvHeader.Done
            "FAIL" -> {
                require(length in 1..1024 * 1024) { "Invalid sync FAIL length: $length" }
                RecvHeader.Fail(length)
            }
            else -> throw AdbException("Unexpected sync response: $id")
        }
    }

    /**
     * Builds an ADB sync SEND v1 stream:
     * SEND + len + "path,mode", DATA + len + bytes..., DONE + mtime.
     * All length and mtime fields are little-endian.
     */
    fun encodeSendV1(
        remotePath: String,
        data: ByteArray,
        mode: Int = REGULAR_FILE_MODE_0644,
        mtime: Int = 0,
        chunkSize: Int = SYNC_DATA_MAX,
    ): ByteArray {
        require(chunkSize in 1..SYNC_DATA_MAX) { "Invalid sync chunk size: $chunkSize" }

        val out = ByteArrayOutputStream()
        out.write(encodeSendHeader(remotePath, mode))

        var offset = 0
        while (offset < data.size) {
            val count = minOf(chunkSize, data.size - offset)
            out.write(encodeDataChunk(data, offset, count))
            offset += count
        }

        out.write(encodeDone(mtime))
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLeInt(value: Int) {
        val bytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        write(bytes)
    }
}
