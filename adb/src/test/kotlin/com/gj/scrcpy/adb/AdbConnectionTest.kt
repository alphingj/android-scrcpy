package com.gj.scrcpy.adb

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher

class AdbConnectionTest {
    private val key = AdbKey.generate()

    @Test
    fun handshakeThenShellReturnsModel() = runBlocking {
        val transport = FakeTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val token = ByteArray(20) { (it * 3).toByte() }

        val device = scope.async(Dispatchers.IO) {
            val cnxn = transport.readPacket()
            assertEquals(AdbConstants.A_CNXN, cnxn.command)
            assertEquals(AdbConstants.A_VERSION, cnxn.arg0)
            assertEquals("host::", String(cnxn.payload))

            transport.writePacket(AdbPacket(AdbConstants.A_AUTH, AdbConstants.AUTH_TOKEN, 0, token))

            val signature = transport.readPacket()
            assertEquals(AdbConstants.A_AUTH, signature.command)
            assertEquals(AdbConstants.AUTH_SIGNATURE, signature.arg0)
            verifySignature(token, signature.payload)

            transport.writePacket(
                AdbPacket(
                    AdbConstants.A_CNXN,
                    AdbConstants.A_VERSION,
                    256 * 1024,
                    "device::ro.product.name=test;ro.product.model=Test Phone;ro.product.device=test;features=shell_v2,cmd"
                        .toByteArray(),
                ),
            )

            val open = transport.readPacket()
            assertEquals(AdbConstants.A_OPEN, open.command)
            assertEquals(0, open.arg1)
            assertEquals("shell:getprop ro.product.model", String(open.payload).trimEnd('\u0000'))

            transport.writePacket(AdbPacket(AdbConstants.A_OKAY, 77, open.arg0))
            transport.writePacket(
                AdbPacket(AdbConstants.A_WRTE, 77, open.arg0, "Test Phone\n".toByteArray()),
            )

            val ack = transport.readPacket()
            assertEquals(AdbConstants.A_OKAY, ack.command)
            assertEquals(open.arg0, ack.arg0)
            assertEquals(77, ack.arg1)

            transport.writePacket(AdbPacket(AdbConstants.A_CLSE, 77, open.arg0))
        }

        val connection = AdbConnection(transport, key, scope)
        val info = connection.connect()
        assertEquals("Test Phone", info.model)
        assertTrue(info.features.contains("shell_v2"))

        val output = connection.shell("getprop ro.product.model")
        assertEquals("Test Phone\n", output)

        device.await()
        connection.close()
        scope.cancel()
    }

    @Test
    fun secondAuthTokenSendsPublicKeyAndWaitsForAuthorization() = runBlocking {
        val transport = FakeTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val connection = AdbConnection(transport, key, scope)
        val states = Collections.synchronizedList(mutableListOf<AdbConnectionState>())
        val collector = scope.launch(Dispatchers.Unconfined) { connection.state.collect { states.add(it) } }

        val device = scope.async(Dispatchers.IO) {
            val cnxn = transport.readPacket()
            assertEquals(AdbConstants.A_CNXN, cnxn.command)
            transport.writePacket(
                AdbPacket(AdbConstants.A_AUTH, AdbConstants.AUTH_TOKEN, 0, ByteArray(20) { 1 }),
            )
            val signature = transport.readPacket()
            assertEquals(AdbConstants.AUTH_SIGNATURE, signature.arg0)

            transport.writePacket(
                AdbPacket(AdbConstants.A_AUTH, AdbConstants.AUTH_TOKEN, 0, ByteArray(20) { 2 }),
            )
            val publicKey = transport.readPacket()
            assertEquals(AdbConstants.A_AUTH, publicKey.command)
            assertEquals(AdbConstants.AUTH_RSAPUBLICKEY, publicKey.arg0)
            assertArrayEquals(key.publicKeyPayload(), publicKey.payload)

            withTimeout(3_000) {
                while (AdbConnectionState.WaitingForAuthorization !in states) {
                    delay(10)
                }
            }

            transport.writePacket(
                AdbPacket(
                    AdbConstants.A_CNXN,
                    AdbConstants.A_VERSION,
                    256 * 1024,
                    "device::ro.product.model=Allowed Phone".toByteArray(),
                ),
            )
        }

        val info = connection.connect()
        assertEquals("Allowed Phone", info.model)
        device.await()
        assertTrue(states.contains(AdbConnectionState.WaitingForAuthorization))
        assertTrue(states.contains(AdbConnectionState.Connected))
        collector.cancel()
        connection.close()
        scope.cancel()
    }

    @Test
    fun pushSendsSyncV1StreamAndReadsOkayStatus() = runBlocking {
        val transport = FakeTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val path = "/data/local/tmp/test.bin"
        val data = byteArrayOf(10, 20, 30, 40, 50)
        val expected = AdbSync.encodeSendV1(path, data, mtime = 0)

        val device = scope.async(Dispatchers.IO) {
            transport.readPacket() // CNXN
            transport.writePacket(
                AdbPacket(
                    AdbConstants.A_CNXN,
                    AdbConstants.A_VERSION,
                    256 * 1024,
                    "device::ro.product.model=Sync Phone".toByteArray(),
                ),
            )

            val open = transport.readPacket()
            assertEquals(AdbConstants.A_OPEN, open.command)
            assertEquals("sync:", String(open.payload).trimEnd('\u0000'))

            val hostLocal = open.arg0
            val deviceLocal = 55
            transport.writePacket(AdbPacket(AdbConstants.A_OKAY, deviceLocal, hostLocal))

            val received = ByteArrayOutputStream()
            while (received.size() < expected.size) {
                val packet = transport.readPacket()
                assertEquals(AdbConstants.A_WRTE, packet.command)
                assertEquals(hostLocal, packet.arg0)
                assertEquals(deviceLocal, packet.arg1)
                transport.writePacket(AdbPacket(AdbConstants.A_OKAY, deviceLocal, hostLocal))
                received.write(packet.payload)
            }
            assertArrayEquals(expected, received.toByteArray())

            val status = ByteArrayOutputStream()
            status.write("OKAY".toByteArray())
            status.write(byteArrayOf(0, 0, 0, 0))
            transport.writePacket(AdbPacket(AdbConstants.A_WRTE, deviceLocal, hostLocal, status.toByteArray()))
        }

        val connection = AdbConnection(transport, key, scope)
        connection.connect()
        assertNotNull(connection.deviceInfo())
        connection.push(path, data)
        device.await()
        connection.close()
        scope.cancel()
    }

    @Test
    fun pullStreamsSyncRecvDataAndDone() = runBlocking {
        val transport = FakeTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val path = "/sdcard/backup.txt"
        val fileData = "hello backup".toByteArray()

        val device = scope.async(Dispatchers.IO) {
            transport.readPacket() // CNXN
            transport.writePacket(
                AdbPacket(
                    AdbConstants.A_CNXN,
                    AdbConstants.A_VERSION,
                    256 * 1024,
                    "device::ro.product.model=Pull Phone".toByteArray(),
                ),
            )
            val open = transport.readPacket()
            assertEquals("sync:", String(open.payload).trimEnd('\u0000'))
            val hostLocal = open.arg0
            val deviceLocal = 56
            transport.writePacket(AdbPacket(AdbConstants.A_OKAY, deviceLocal, hostLocal))

            val request = ByteArrayOutputStream()
            val expected = AdbSync.encodeRecv(path)
            while (request.size() < expected.size) {
                val packet = transport.readPacket()
                transport.writePacket(AdbPacket(AdbConstants.A_OKAY, deviceLocal, hostLocal))
                request.write(packet.payload)
            }
            assertArrayEquals(expected, request.toByteArray())

            val dataHeader = "DATA".toByteArray() + byteArrayOf(fileData.size.toByte(), 0, 0, 0)
            transport.writePacket(
                AdbPacket(AdbConstants.A_WRTE, deviceLocal, hostLocal, dataHeader + fileData),
            )
            val ack = transport.readPacket()
            assertEquals(AdbConstants.A_OKAY, ack.command)
            transport.writePacket(
                AdbPacket(AdbConstants.A_WRTE, deviceLocal, hostLocal, "DONE".toByteArray() + ByteArray(4)),
            )
            transport.readPacket()
        }

        val connection = AdbConnection(transport, key, scope)
        connection.connect()
        val received = ByteArrayOutputStream()
        val total = connection.pull(path) { received.write(it) }
        assertEquals(fileData.size.toLong(), total)
        assertArrayEquals(fileData, received.toByteArray())
        device.await()
        connection.close()
        scope.cancel()
    }

    @Test
    fun streamBackpressureWithholdsOkayUntilBufferedChunkIsConsumed() = runBlocking {
        val transport = FakeTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ninthAcked = AtomicBoolean(false)

        val device = scope.async(Dispatchers.IO) {
            transport.readPacket() // CNXN
            transport.writePacket(
                AdbPacket(
                    AdbConstants.A_CNXN,
                    AdbConstants.A_VERSION,
                    256 * 1024,
                    "device::ro.product.model=Backpressure Phone".toByteArray(),
                ),
            )
            val open = transport.readPacket()
            assertEquals(AdbConstants.A_OPEN, open.command)
            val hostLocal = open.arg0
            val deviceLocal = 91
            transport.writePacket(AdbPacket(AdbConstants.A_OKAY, deviceLocal, hostLocal))

            repeat(8) { index ->
                transport.writePacket(
                    AdbPacket(
                        AdbConstants.A_WRTE,
                        deviceLocal,
                        hostLocal,
                        "chunk$index".toByteArray(),
                    ),
                )
                val ack = transport.readPacket()
                assertEquals(AdbConstants.A_OKAY, ack.command)
            }
            // The host's chunk buffer is full, so this packet must not be
            // acknowledged until the consumer reads one buffered chunk.
            transport.writePacket(
                AdbPacket(AdbConstants.A_WRTE, deviceLocal, hostLocal, "chunk8".toByteArray()),
            )
            val ninthAck = transport.readPacket()
            assertEquals(AdbConstants.A_OKAY, ninthAck.command)
            ninthAcked.set(true)
        }

        val connection = AdbConnection(transport, key, scope)
        connection.connect()
        val stream = connection.openStream("shell:backpressure")
        try {
            delay(500)
            assertFalse("ninth packet was acknowledged before consumer read", ninthAcked.get())
            val received = StringBuilder()
            val buffer = ByteArray(6)
            repeat(9) {
                var offset = 0
                while (offset < buffer.size) {
                    val read = stream.read(buffer, offset, buffer.size - offset)
                    assertTrue("unexpected end of stream", read > 0)
                    offset += read
                }
                received.append(String(buffer, Charsets.UTF_8))
            }
            assertEquals("chunk0chunk1chunk2chunk3chunk4chunk5chunk6chunk7chunk8", received.toString())
            withTimeout(2_000) {
                while (!ninthAcked.get()) delay(10)
            }
            device.await()
        } finally {
            connection.close()
            scope.cancel()
        }
    }

    private fun verifySignature(token: ByteArray, signature: ByteArray) {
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

    private class FakeTransport : AdbTransport {
        private val hostIn = PipedInputStream(1 shl 20)
        private val deviceOut = PipedOutputStream(hostIn)
        private val deviceIn = PipedInputStream(1 shl 20)
        private val hostOut = PipedOutputStream(deviceIn)

        @Volatile
        private var open = true

        override val isOpen: Boolean get() = open

        override suspend fun readFully(buffer: ByteArray): Boolean = withContext(Dispatchers.IO) {
            var offset = 0
            try {
                while (offset < buffer.size) {
                    val count = hostIn.read(buffer, offset, buffer.size - offset)
                    if (count < 0) return@withContext false
                    offset += count
                }
                true
            } catch (e: IOException) {
                false
            }
        }

        override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
            hostOut.write(data)
            hostOut.flush()
        }

        override suspend fun close() {
            open = false
            runCatching { hostIn.close() }
            runCatching { hostOut.close() }
            runCatching { deviceIn.close() }
            runCatching { deviceOut.close() }
        }

        fun readPacket(): AdbPacket {
            val headerBytes = ByteArray(AdbConstants.HEADER_SIZE)
            readFullyDevice(headerBytes)
            val header = AdbPacket.parseHeader(headerBytes)
            val payload = ByteArray(header.dataLength)
            if (payload.isNotEmpty()) readFullyDevice(payload)
            return AdbPacket(header.command, header.arg0, header.arg1, payload)
        }

        fun writePacket(packet: AdbPacket) {
            deviceOut.write(packet.encodeHeader())
            if (packet.payload.isNotEmpty()) deviceOut.write(packet.payload)
            deviceOut.flush()
        }

        private fun readFullyDevice(buffer: ByteArray) {
            var offset = 0
            while (offset < buffer.size) {
                val count = deviceIn.read(buffer, offset, buffer.size - offset)
                if (count < 0) throw IOException("device pipe closed")
                offset += count
            }
        }
    }
}
