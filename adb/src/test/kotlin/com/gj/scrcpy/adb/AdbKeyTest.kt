package com.gj.scrcpy.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher

class AdbKeyTest {
    private val key = AdbKey.generate()

    @Test
    fun publicKeyStringUsesAndroidBase64FormatWithIdentity() {
        val parts = key.publicKeyString.split(' ')
        assertEquals(2, parts.size)
        assertEquals("scrcpy@controller", parts[1])

        val decoded = Base64.getDecoder().decode(parts[0])
        assertEquals(524, decoded.size)

        val buffer = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buffer.int) // modulus size in 32-bit words
        val n0inv = buffer.int
        val modulusLe = ByteArray(256).also { buffer.get(it) }
        val rrLe = ByteArray(256).also { buffer.get(it) }
        val exponent = buffer.int
        assertEquals(65537, exponent)

        // The modulus bytes must be the little-endian form of the key modulus.
        val modulusBe = ByteArray(256)
        for (i in 0 until 256) {
            modulusBe[i] = modulusLe[255 - i]
        }
        assertEquals(key.modulus, BigInteger(1, modulusBe))

        // n0inv = -1 / N[0] mod 2^32, i.e. N[0] * n0inv == -1 mod 2^32.
        val n0 = key.modulus.and(BigInteger.valueOf(0xFFFFFFFFL))
        val n0invUnsigned = BigInteger.valueOf(n0inv.toLong() and 0xFFFFFFFFL)
        val modulus32 = BigInteger.ONE.shiftLeft(32)
        assertEquals(
            BigInteger.valueOf(0xFFFFFFFFL),
            n0.multiply(n0invUnsigned).mod(modulus32),
        )

        // rr = (2^2048)^2 mod N.
        val rrBe = ByteArray(256)
        for (i in 0 until 256) {
            rrBe[i] = rrLe[255 - i]
        }
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(key.modulus), BigInteger(1, rrBe))
    }

    @Test
    fun publicKeyPayloadIsNulTerminated() {
        val payload = key.publicKeyPayload()
        assertEquals(key.publicKeyString.length + 1, payload.size)
        assertEquals(0, payload.last().toInt())
    }

    @Test
    fun signTokenMatchesRsaPkcs1Sha1DigestInfo() {
        val token = ByteArray(20) { (it + 1).toByte() }
        val signature = key.signToken(token)
        assertEquals(256, signature.size)

        val factory = KeyFactory.getInstance("RSA")
        val publicKey = factory.generatePublic(RSAPublicKeySpec(key.modulus, key.exponent)) as RSAPublicKey
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, publicKey)
        val recovered = cipher.doFinal(signature)

        val expected = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        ) + token
        assertArrayEquals(expected, recovered)
    }

    @Test
    fun pkcs8RoundTripPreservesIdentity() {
        val encoded = key.privateKey.encoded
        val restored = AdbKey.fromPkcs8(encoded)
        assertEquals(key.publicKeyString, restored.publicKeyString)
        val token = ByteArray(20) { 7 }
        assertArrayEquals(key.signToken(token), restored.signToken(token))
    }

    @Test
    fun generatedKeyIs2048Bits() {
        assertEquals(2048, key.modulus.bitLength())
        assertEquals(BigInteger.valueOf(65537), key.exponent)
    }
}
