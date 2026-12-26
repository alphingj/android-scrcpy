package com.gj.scrcpy.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class Spake2Test {
    @Test
    fun clientAndServerDeriveSameKey() {
        val password = "123456".toByteArray() + ByteArray(64) { it.toByte() }
        val alice = Spake2.newClient()
        val bob = Spake2.newServer()
        val aMsg = alice.generateMsg(password)
        val bMsg = bob.generateMsg(password)
        assertEquals(32, aMsg.size)
        assertEquals(32, bMsg.size)
        val aKey = alice.processMsg(bMsg, 64)
        val bKey = bob.processMsg(aMsg, 64)
        assertEquals(64, aKey.size)
        assertArrayEquals(aKey, bKey)
    }

    @Test
    fun wrongPasswordDoesNotMatch() {
        val alice = Spake2.newClient()
        val bob = Spake2.newServer()
        val aMsg = alice.generateMsg("123456".toByteArray())
        val bMsg = bob.generateMsg("654321".toByteArray())
        val aKey = alice.processMsg(bMsg, 64)
        val bKey = bob.processMsg(aMsg, 64)
        assertFalse(MessageDigest.isEqual(aKey, bKey))
    }

    @Test
    fun deterministicRandomMatchesApacheReferenceVectors() {
        val rnd = ByteArray(64) { (it * 7 + 3).toByte() }
        val password = "123456".toByteArray()
        val client = Spake2.newClient()
        val server = Spake2.newServer()
        val clientMsg = client.generateMsgWithRandom(password, rnd)
        val serverMsg = server.generateMsgWithRandom(password, rnd)
        assertEquals("4021b1beb065eacb052a727e63535603d60755cf7d7b5aaff14cc53a9dd7210e", hex(clientMsg))
        assertEquals("354310b3e6bb7e58ad285049a8fae836e9606da9632b6bd5f7016b6071c147d7", hex(serverMsg))
        val clientKey = client.processMsg(serverMsg, 64)
        val serverKey = server.processMsg(clientMsg, 64)
        assertEquals(
            "50ac72bd62c5bd505b6c3232df36aaac1322bfabb60fc4205445572436d2121e29d75827d3b540f1ffec0f1b3632f40968e59bea4f6875541cc26a6708c4c1fb",
            hex(clientKey),
        )
        assertArrayEquals(clientKey, serverKey)
        val other = Spake2.newClient().generateMsgWithRandom(password, ByteArray(64) { 9 })
        assertNotEquals(clientMsg.toList(), other.toList())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun pairingProtocolFramesHkdfAndAesGcm() {
        val frame = AdbPairingProtocol.encodeFrame(AdbPairingProtocol.TYPE_SPAKE2_MSG, byteArrayOf(1, 2, 3, 4))
        assertEquals(10, frame.size)
        assertEquals(1, frame[0].toInt())
        assertEquals(0, frame[1].toInt())
        assertEquals(4, frame[5].toInt())
        val decoded = AdbPairingProtocol.readFrame(ByteArrayInputStream(frame))
        assertTrue(decoded != null)
        assertEquals(0, decoded!!.first)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), decoded.second)

        val okm = AdbPairingProtocol.hkdfSha256(ByteArray(32) { it.toByte() }, AdbPairingProtocol.HKDF_INFO.toByteArray(), 16)
        assertEquals("3850e46f2040c65eb96e5ccf947b5676", okm.joinToString("") { "%02x".format(it) })

        val peerInfo = AdbPairingProtocol.buildPeerInfo("QUJD test@host")
        assertEquals(AdbPairingProtocol.PEER_INFO_SIZE, peerInfo.size)
        assertEquals(AdbPairingProtocol.TYPE_ADB_RSA_PUB_KEY, peerInfo[0].toInt())
        assertEquals("QUJD test@host", String(peerInfo, 1, 14, Charsets.US_ASCII))

        val key = ByteArray(16) { (it + 1).toByte() }
        val box = AdbPairingProtocol.AesGcmBox(key)
        val ciphertext = box.encrypt("hello pairing".toByteArray())
        val decryptBox = AdbPairingProtocol.AesGcmBox(key)
        assertArrayEquals("hello pairing".toByteArray(), decryptBox.decrypt(ciphertext))
        assertEquals(ciphertext.size, "hello pairing".toByteArray().size + 16)
    }
}
