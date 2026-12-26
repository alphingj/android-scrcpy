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
