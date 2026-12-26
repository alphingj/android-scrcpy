package com.gj.scrcpycontroller.scrcpy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ControlMessagesTest {
    @Test
    fun keycodeMessageLayoutIsBigEndian() {
        val bytes = ControlMessages.injectKeycode(
            action = ControlMessages.ACTION_DOWN,
            keycode = ControlMessages.KEYCODE_BACK,
            repeat = 2,
            metaState = 0x41,
        )
        assertEquals(14, bytes.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0, buffer.get().toInt())
        assertEquals(0, buffer.get().toInt())
        assertEquals(ControlMessages.KEYCODE_BACK, buffer.int)
        assertEquals(2, buffer.int)
        assertEquals(0x41, buffer.int)
    }

    @Test
    fun textMessageLayoutAndChunking() {
        val text = "hello \u65e5\u672c\u8a9e"
        val bytes = ControlMessages.injectText(text)
        val expected = text.toByteArray(Charsets.UTF_8)
        assertEquals(1, bytes[0].toInt())
        assertEquals(expected.size, ByteBuffer.wrap(bytes, 1, 4).order(ByteOrder.BIG_ENDIAN).int)
        assertEquals(text, String(bytes, 5, expected.size, Charsets.UTF_8))

        val long = "a".repeat(299) + "\uD83D\uDE00" + "b"
        val chunks = ControlMessages.injectTextChunks(long)
        assertEquals(2, chunks.size)
        val firstLen = ByteBuffer.wrap(chunks[0], 1, 4).order(ByteOrder.BIG_ENDIAN).int
        val secondLen = ByteBuffer.wrap(chunks[1], 1, 4).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(299, firstLen)
        assertEquals(5, secondLen)
        val reassembled = chunks.joinToString("") { chunk ->
            val len = ByteBuffer.wrap(chunk, 1, 4).order(ByteOrder.BIG_ENDIAN).int
            String(chunk, 5, len, Charsets.UTF_8)
        }
        assertEquals(long, reassembled)
    }

    @Test
    fun touchMessageLayoutMatchesPinnedProtocol() {
        val bytes = ControlMessages.injectTouch(
            action = ControlMessages.ACTION_MOVE,
            pointerId = 0x0102030405060708L,
            x = 120,
            y = 340,
            screenWidth = 1080,
            screenHeight = 2400,
            pressure = 0.5f,
            actionButton = 0,
            buttons = 0,
        )
        assertEquals(32, bytes.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals(ControlMessages.TYPE_INJECT_TOUCH_EVENT, buffer.get().toInt())
        assertEquals(ControlMessages.ACTION_MOVE, buffer.get().toInt())
        assertEquals(0x0102030405060708L, buffer.long)
        assertEquals(120, buffer.int)
        assertEquals(340, buffer.int)
        assertEquals(1080.toShort(), buffer.short)
        assertEquals(2400.toShort(), buffer.short)
        assertEquals(0x8000.toShort(), buffer.short)
        assertEquals(0, buffer.int)
        assertEquals(0, buffer.int)

        val up = ControlMessages.injectTouch(
            action = ControlMessages.ACTION_UP,
            pointerId = 1,
            x = 0,
            y = 0,
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertEquals(0, ByteBuffer.wrap(up, 22, 2).short.toInt())
    }

    @Test
    fun scrollMessageLayoutMatchesPinnedProtocol() {
        val bytes = ControlMessages.injectScroll(
            x = 10,
            y = 20,
            screenWidth = 1080,
            screenHeight = 2400,
            hScroll = 8f,
            vScroll = -16f,
            buttons = 1,
        )
        assertEquals(21, bytes.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals(ControlMessages.TYPE_INJECT_SCROLL_EVENT, buffer.get().toInt())
        assertEquals(10, buffer.int)
        assertEquals(20, buffer.int)
        assertEquals(1080.toShort(), buffer.short)
        assertEquals(2400.toShort(), buffer.short)
        assertEquals(0x4000.toShort(), buffer.short)
        assertEquals((-0x8000).toShort(), buffer.short)
        assertEquals(1, buffer.int)
    }

    @Test
    fun miscControlMessages() {
        assertEquals(2, ControlMessages.backOrScreenOn(ControlMessages.ACTION_DOWN).size)
        assertEquals(ControlMessages.TYPE_SET_DISPLAY_POWER, ControlMessages.setDisplayPower(false)[0].toInt())
        assertEquals(0, ControlMessages.setDisplayPower(false)[1].toInt())
        assertEquals(1, ControlMessages.setDisplayPower(true)[1].toInt())
        assertEquals(1, ControlMessages.rotateDevice().size)

        val clipboard = ControlMessages.setClipboard(42L, "hi", paste = true)
        assertEquals(1 + 8 + 1 + 4 + 2, clipboard.size)
        val buffer = ByteBuffer.wrap(clipboard).order(ByteOrder.BIG_ENDIAN)
        assertEquals(ControlMessages.TYPE_SET_CLIPBOARD, buffer.get().toInt())
        assertEquals(42L, buffer.long)
        assertEquals(1, buffer.get().toInt())
        assertEquals(2, buffer.int)
        assertEquals("hi", String(clipboard, 14, 2, Charsets.UTF_8))
    }

    @Test
    fun decodesDeviceMessages() {
        val clipboard = ByteBuffer.allocate(1 + 4 + 3)
            .put(DeviceMessageCodec.TYPE_CLIPBOARD.toByte())
            .putInt(3)
            .put("abc".toByteArray())
            .array()
        val decoded = DeviceMessageCodec.decode(clipboard)
        assertNotNull(decoded)
        assertEquals(DeviceMessage.Clipboard("abc"), decoded!!.first)
        assertEquals(clipboard.size, decoded.second)
        assertNull(DeviceMessageCodec.decode(clipboard.copyOf(4)))

        val ack = ByteBuffer.allocate(1 + 8)
            .put(DeviceMessageCodec.TYPE_ACK_CLIPBOARD.toByte())
            .putLong(7L)
            .array()
        assertEquals(DeviceMessage.AckClipboard(7L), DeviceMessageCodec.decode(ack)!!.first)
        assertTrue(DeviceMessageCodec.decode(ack.copyOf(2)) == null)
    }
}
