package com.gj.scrcpy.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.interfaces.RSAPublicKey

class AdbCertificateTest {
    @Test
    fun generatesParseableSelfSignedCertificateMatchingAdbKey() {
        val key = AdbKey.generate()
        val cert = AdbCertificate.createSelfSigned(key)
        val publicKey = cert.publicKey as RSAPublicKey
        assertEquals(key.modulus, publicKey.modulus)
        assertEquals(key.exponent, publicKey.publicExponent)
        cert.checkValidity()
        cert.verify(publicKey)
        assertTrue(cert.subjectX500Principal.name.contains("CN=scrcpy"))
    }
}
