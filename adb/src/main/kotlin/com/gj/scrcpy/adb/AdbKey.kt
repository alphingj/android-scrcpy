package com.gj.scrcpy.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher

/**
 * ADB RSA-2048 identity. The token signature is PKCS#1 v1.5 over a SHA-1
 * DigestInfo wrapper around the 20-byte token, matching adb's RSA_sign(NID_sha1).
 */
class AdbKey(
    val privateKey: PrivateKey,
    val publicKeyString: String,
    val modulus: BigInteger,
    val exponent: BigInteger,
) {
    fun signToken(token: ByteArray): ByteArray {
        require(token.size == AdbConstants.TOKEN_SIZE) { "ADB token must be 20 bytes" }
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(SHA1_DIGEST_INFO + token)
    }

    fun publicKeyPayload(): ByteArray =
        (publicKeyString + "\u0000").toByteArray(Charsets.UTF_8)

    companion object {
        private const val ANDROID_PUBKEY_MODULUS_SIZE = 256
        private const val ANDROID_PUBKEY_MODULUS_SIZE_WORDS = 64
        private const val ANDROID_PUBKEY_ENCODED_SIZE = 524

        private val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )

        fun generate(username: String = "scrcpy", hostname: String = "controller"): AdbKey {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048)
            val pair = generator.generateKeyPair()
            return fromPrivateKey(pair.private, username, hostname)
        }

        fun fromPrivateKey(
            privateKey: PrivateKey,
            username: String = "scrcpy",
            hostname: String = "controller",
        ): AdbKey {
            val rsa = privateKey as? RSAPrivateKey
                ?: throw IllegalArgumentException("Not an RSA private key")
            val exponent = (rsa as? RSAPrivateCrtKey)?.publicExponent
                ?: BigInteger.valueOf(65537)
            val publicKeyString = buildPublicKeyString(rsa.modulus, exponent, username, hostname)
            return AdbKey(privateKey, publicKeyString, rsa.modulus, exponent)
        }

        fun fromPkcs8(
            encodedPrivateKey: ByteArray,
            username: String = "scrcpy",
            hostname: String = "controller",
        ): AdbKey {
            val factory = KeyFactory.getInstance("RSA")
            val key = factory.generatePrivate(PKCS8EncodedKeySpec(encodedPrivateKey))
            return fromPrivateKey(key, username, hostname)
        }

        fun buildPublicKeyString(
            modulus: BigInteger,
            exponent: BigInteger,
            username: String = "scrcpy",
            hostname: String = "controller",
        ): String {
            val encoded = encodeAndroidPublicKey(modulus, exponent)
            val base64 = Base64.getEncoder().encodeToString(encoded)
            return "$base64 $username@$hostname"
        }

        /**
         * Android's RSAPublicKey binary layout, as encoded by libcrypto_utils
         * android_pubkey_encode at the pinned ADB sources:
         * u32 modulus_size_words, u32 n0inv, u8 modulus[256] LE, u8 rr[256] LE, u32 exponent.
         */
        fun encodeAndroidPublicKey(modulus: BigInteger, exponent: BigInteger): ByteArray {
            require(modulus.bitLength() == 2048) { "ADB key modulus must be 2048 bits" }
            val modulusLe = toLittleEndianFixed(modulus, ANDROID_PUBKEY_MODULUS_SIZE)

            val r32 = BigInteger.ONE.shiftLeft(32)
            val lowWord = modulus.and(BigInteger.valueOf(0xFFFFFFFFL))
            val inverse = lowWord.modInverse(r32)
            val n0inv = r32.subtract(inverse).and(BigInteger.valueOf(0xFFFFFFFFL))

            val rr = BigInteger.ONE.shiftLeft(4096).mod(modulus)
            val rrLe = toLittleEndianFixed(rr, ANDROID_PUBKEY_MODULUS_SIZE)

            val buffer = ByteBuffer.allocate(ANDROID_PUBKEY_ENCODED_SIZE)
                .order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(ANDROID_PUBKEY_MODULUS_SIZE_WORDS)
            buffer.putInt(n0inv.toLong().toInt())
            buffer.put(modulusLe)
            buffer.put(rrLe)
            buffer.putInt(exponent.toInt())
            return buffer.array()
        }

        private fun toLittleEndianFixed(value: BigInteger, size: Int): ByteArray {
            val bigEndian = value.toByteArray()
            val stripped = if (bigEndian.size > 1 && bigEndian[0].toInt() == 0) {
                bigEndian.copyOfRange(1, bigEndian.size)
            } else {
                bigEndian
            }
            require(stripped.size <= size) { "Value does not fit in $size bytes" }
            val result = ByteArray(size)
            for (i in stripped.indices) {
                result[i] = stripped[stripped.size - 1 - i]
            }
            return result
        }
    }
}
