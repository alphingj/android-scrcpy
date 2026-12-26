package com.gj.scrcpy.adb

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Pure-Kotlin framing, HKDF, AES-GCM and PeerInfo helpers for ADB pairing. */
object AdbPairingProtocol {
    const val FRAME_VERSION = 1
    const val TYPE_SPAKE2_MSG = 0
    const val TYPE_PEER_INFO = 1
    const val TYPE_ADB_RSA_PUB_KEY = 0
    const val TYPE_ADB_DEVICE_GUID = 1
    const val PEER_INFO_SIZE = 8192
    const val MAX_FRAME_SIZE = 2 * PEER_INFO_SIZE
    const val EXPORTED_KEY_LABEL = "adb-label\u0000"
    const val EXPORTED_KEY_SIZE = 64
    const val HKDF_INFO = "adb pairing_auth aes-128-gcm key"

    fun encodeFrame(type: Int, payload: ByteArray): ByteArray {
        val header = ByteArray(6)
        header[0] = FRAME_VERSION.toByte()
        header[1] = type.toByte()
        val len = payload.size
        header[2] = (len ushr 24).toByte()
        header[3] = (len ushr 16).toByte()
        header[4] = (len ushr 8).toByte()
        header[5] = len.toByte()
        return header + payload
    }

    /** Reads one pairing frame; returns null on EOF or invalid framing. */
    fun readFrame(input: InputStream): Pair<Int, ByteArray>? {
        val header = ByteArray(6)
        var offset = 0
        while (offset < 6) {
            val read = input.read(header, offset, 6 - offset)
            if (read < 0) return if (offset == 0) null else null
            offset += read
        }
        if ((header[0].toInt() and 0xFF) != FRAME_VERSION) return null
        val type = header[1].toInt() and 0xFF
        val len = ((header[2].toInt() and 0xFF) shl 24) or
            ((header[3].toInt() and 0xFF) shl 16) or
            ((header[4].toInt() and 0xFF) shl 8) or
            (header[5].toInt() and 0xFF)
        if (len <= 0 || len > MAX_FRAME_SIZE) return null
        val payload = ByteArray(len)
        offset = 0
        while (offset < len) {
            val read = input.read(payload, offset, len - offset)
            if (read < 0) return null
            offset += read
        }
        return type to payload
    }

    /** HKDF-SHA256 with zero 32-byte salt and info, returning outLen bytes. */
    fun hkdfSha256(ikm: ByteArray, info: ByteArray, outLen: Int): ByteArray {
        require(outLen in 1..255 * 32) { "Invalid HKDF length: $outLen" }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (out.size() < outLen) {
            mac.reset()
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val take = minOf(previous.size, outLen - out.size())
            out.write(previous, 0, take)
            counter++
        }
        return out.toByteArray()
    }

    fun aesKey(keyMaterial: ByteArray): ByteArray =
        hkdfSha256(keyMaterial, HKDF_INFO.toByteArray(StandardCharsets.US_ASCII), 16)

    fun buildPeerInfo(publicKeyString: String): ByteArray {
        val info = ByteArray(PEER_INFO_SIZE)
        info[0] = TYPE_ADB_RSA_PUB_KEY.toByte()
        val bytes = publicKeyString.toByteArray(StandardCharsets.US_ASCII)
        require(bytes.size <= PEER_INFO_SIZE - 2) { "ADB public key is too long" }
        System.arraycopy(bytes, 0, info, 1, minOf(bytes.size, PEER_INFO_SIZE - 2))
        return info
    }

    /** AES-128-GCM with a 12-byte little-endian nonce derived from a per-direction sequence. */
    class AesGcmBox(private val key: ByteArray) {
        private var sequence = 0L

        fun encrypt(data: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, nonce(sequence++)),
            )
            return cipher.doFinal(data)
        }

        fun decrypt(data: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(128, nonce(sequence++)),
            )
            return cipher.doFinal(data)
        }

        private fun nonce(seq: Long): ByteArray {
            val nonce = ByteArray(12)
            var value = seq
            for (i in 0 until 8) {
                nonce[i] = (value and 0xFF).toByte()
                value = value ushr 8
            }
            return nonce
        }
    }
}
