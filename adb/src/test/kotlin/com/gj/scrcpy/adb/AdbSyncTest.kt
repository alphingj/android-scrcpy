package com.gj.scrcpy.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class AdbSyncTest {
    @Test
    fun encodesRecvRequest() {
        val encoded = AdbSync.encodeRecv("/sdcard/a.txt")
        val expected = "RECV".toByteArray() + byteArrayOf(13, 0, 0, 0) + "/sdcard/a.txt".toByteArray()
        assertArrayEquals(expected, encoded)
    }

    @Test
    fun framesStreamingSend() {
        val header = AdbSync.encodeSendHeader("/data/local/tmp/app.apk", AdbSync.REGULAR_FILE_MODE_0644)
        val expectedHeader = "SEND".toByteArray() +
            byteArrayOf(29, 0, 0, 0) +
            "/data/local/tmp/app.apk,33188".toByteArray()
        assertArrayEquals(expectedHeader, header)

        val chunk = AdbSync.encodeDataChunk("hello".toByteArray())
        assertArrayEquals("DATA".toByteArray() + byteArrayOf(5, 0, 0, 0) + "hello".toByteArray(), chunk)

        val slice = AdbSync.encodeDataChunk("xxhelloyy".toByteArray(), 2, 5)
        assertArrayEquals("DATA".toByteArray() + byteArrayOf(5, 0, 0, 0) + "hello".toByteArray(), slice)

        assertArrayEquals("DONE".toByteArray() + ByteArray(4), AdbSync.encodeDone())
        assertEquals(AdbSync.SendResponse.Okay, AdbSync.parseSendResponse("OKAY".toByteArray() + ByteArray(4)))
        assertEquals(AdbSync.SendResponse.Fail(3), AdbSync.parseSendResponse("FAIL".toByteArray() + byteArrayOf(3, 0, 0, 0)))
    }

    @Test
    fun parsesRecvHeaders() {
        assertEquals(AdbSync.RecvHeader.Data(100), AdbSync.parseRecvHeader("DATA".toByteArray() + byteArrayOf(100, 0, 0, 0)))
        assertEquals(AdbSync.RecvHeader.Done, AdbSync.parseRecvHeader("DONE".toByteArray() + ByteArray(4)))
        assertEquals(AdbSync.RecvHeader.Fail(5), AdbSync.parseRecvHeader("FAIL".toByteArray() + byteArrayOf(5, 0, 0, 0)))
        try {
            AdbSync.parseRecvHeader("BOGUS123".toByteArray())
            fail("expected error")
        } catch (e: AdbException) {
            assertEquals("Unexpected sync response: BOGU", e.message)
        }
    }
}
