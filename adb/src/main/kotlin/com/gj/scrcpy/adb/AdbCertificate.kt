package com.gj.scrcpy.adb

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Builds a minimal self-signed X.509v1 client certificate for the ADB RSA key.
 * Android's adbd uses the certificate public key to match the client against
 * adb_keys; the certificate is signed with the same ADB private key.
 */
object AdbCertificate {
    private const val OID_SHA256_WITH_RSA = "1.2.840.113549.1.1.11"
    private const val OID_RSA_ENCRYPTION = "1.2.840.113549.1.1.1"
    private const val OID_COMMON_NAME = "2.5.4.3"

    fun createSelfSignedDer(key: AdbKey): ByteArray {
        val algorithm = derSequence(derOid(OID_SHA256_WITH_RSA), derNull())
        val name = derSequence(
            derSet(
                derSequence(
                    derOid(OID_COMMON_NAME),
                    derUtf8String("scrcpy"),
                ),
            ),
        )
        val validity = derSequence(
            derUtcTime("200101000000Z"),
            derUtcTime("491231235959Z"),
        )
        val subjectPublicKeyInfo = derSequence(
            derSequence(derOid(OID_RSA_ENCRYPTION), derNull()),
            derBitString(rsaPublicKeyDer(key.modulus, key.exponent)),
        )
        val tbs = derSequence(
            derInteger(BigInteger.ONE),
            algorithm,
            name,
            validity,
            name,
            subjectPublicKeyInfo,
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(key.privateKey)
            update(tbs)
            sign()
        }
        return derSequence(tbs, algorithm, derBitString(signature))
    }

    fun createSelfSigned(key: AdbKey): X509Certificate {
        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(createSelfSignedDer(key).inputStream()) as X509Certificate
    }

    private fun rsaPublicKeyDer(modulus: BigInteger, exponent: BigInteger): ByteArray =
        derSequence(derInteger(modulus), derInteger(exponent))

    private fun derInteger(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return derTag(0x02, raw)
    }

    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)

    private fun derUtf8String(value: String): ByteArray = derTag(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun derUtcTime(value: String): ByteArray = derTag(0x17, value.toByteArray(Charsets.US_ASCII))

    private fun derBitString(content: ByteArray): ByteArray {
        val bytes = ByteArray(content.size + 1)
        bytes[0] = 0
        System.arraycopy(content, 0, bytes, 1, content.size)
        return derTag(0x03, bytes)
    }

    private fun derOid(dotted: String): ByteArray {
        val parts = dotted.split('.').map { it.toInt() }
        require(parts.size >= 2)
        val out = ByteArrayOutputStream()
        out.write(parts[0] * 40 + parts[1])
        for (index in 2 until parts.size) {
            var value = parts[index]
            val chunk = ByteArray(5)
            var count = 0
            chunk[count++] = (value and 0x7F).toByte()
            value = value ushr 7
            while (value > 0) {
                chunk[count++] = ((value and 0x7F) or 0x80).toByte()
                value = value ushr 7
            }
            for (i in count - 1 downTo 0) out.write(chunk[i].toInt())
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(items))

    private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(items))

    private fun concat(items: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) out.write(item)
        return out.toByteArray()
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val length = derLength(content.size)
        val result = ByteArray(1 + length.size + content.size)
        result[0] = tag.toByte()
        System.arraycopy(length, 0, result, 1, length.size)
        System.arraycopy(content, 0, result, 1 + length.size, content.size)
        return result
    }

    private fun derLength(length: Int): ByteArray {
        if (length < 0x80) return byteArrayOf(length.toByte())
        val bytes = mutableListOf<Byte>()
        var value = length
        while (value > 0) {
            bytes.add(0, (value and 0xFF).toByte())
            value = value ushr 8
        }
        return byteArrayOf((0x80 or bytes.size).toByte(), *bytes.toByteArray())
    }
}
