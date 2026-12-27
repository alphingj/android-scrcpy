package com.gj.scrcpycontroller.scrcpy

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Control messages sent to scrcpy-server v5.2.
 * Layouts mirror ControlMessageReader.java and control_msg.c at the pinned tag.
 */
object ControlMessages {
    const val TYPE_INJECT_KEYCODE = 0
    const val TYPE_INJECT_TEXT = 1
    const val TYPE_INJECT_TOUCH_EVENT = 2
    const val TYPE_INJECT_SCROLL_EVENT = 3
    const val TYPE_BACK_OR_SCREEN_ON = 4
    const val TYPE_EXPAND_NOTIFICATION_PANEL = 5
    const val TYPE_EXPAND_SETTINGS_PANEL = 6
    const val TYPE_COLLAPSE_PANELS = 7
    const val TYPE_GET_CLIPBOARD = 8
    const val TYPE_SET_CLIPBOARD = 9
    const val TYPE_SET_DISPLAY_POWER = 10
    const val TYPE_ROTATE_DEVICE = 11
    const val TYPE_RESET_VIDEO = 17

    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val ACTION_MOVE = 2
    const val ACTION_CANCEL = 3

    const val KEYCODE_HOME = 3
    const val KEYCODE_BACK = 4
    const val KEYCODE_VOLUME_UP = 24
    const val KEYCODE_VOLUME_DOWN = 25
    const val KEYCODE_POWER = 26
    const val KEYCODE_APP_SWITCH = 187
    const val KEYCODE_WAKEUP = 224
    const val KEYCODE_SLEEP = 223

    const val INJECT_TEXT_MAX_LENGTH = 300
    const val CLIPBOARD_TEXT_MAX_LENGTH = 256 * 1024 - 14

    fun injectKeycode(
        action: Int,
        keycode: Int,
        repeat: Int = 0,
        metaState: Int = 0,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(14)
        buffer.put(TYPE_INJECT_KEYCODE.toByte())
        buffer.put(action.toByte())
        buffer.putInt(keycode)
        buffer.putInt(repeat)
        buffer.putInt(metaState)
        return buffer.array()
    }

    fun injectText(text: String): ByteArray {
        val bytes = truncateUtf8(text, INJECT_TEXT_MAX_LENGTH)
        val buffer = ByteBuffer.allocate(1 + 4 + bytes.size)
        buffer.put(TYPE_INJECT_TEXT.toByte())
        buffer.putInt(bytes.size)
        buffer.put(bytes)
        return buffer.array()
    }

    /**
     * Splits text into consecutive INJECT_TEXT messages, each whose UTF-8
     * payload is at most 300 bytes and never splits a surrogate pair.
     */
    fun injectTextChunks(text: String, maxBytes: Int = INJECT_TEXT_MAX_LENGTH): List<ByteArray> {
        require(maxBytes > 0)
        if (text.isEmpty()) return emptyList()
        val chunks = mutableListOf<ByteArray>()
        var start = 0
        while (start < text.length) {
            var end = start
            var byteCount = 0
            while (end < text.length) {
                val codePoint = text.codePointAt(end)
                val charCount = Character.charCount(codePoint)
                val encoded = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
                val cost = if (codePoint > 0xFFFF) {
                    encoded.size // surrogate pair: count the encoded size once
                } else {
                    encoded.size
                }
                val next = end + charCount
                if (next > text.length) break
                if (byteCount + cost > maxBytes) break
                byteCount += cost
                end = next
            }
            if (end == start) end = start + Character.charCount(text.codePointAt(start))
            chunks += injectText(text.substring(start, end))
            start = end
        }
        return chunks
    }

    fun injectTouch(
        action: Int,
        pointerId: Long,
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        pressure: Float = if (action == ACTION_UP || action == ACTION_CANCEL) 0f else 1f,
        actionButton: Int = 0,
        buttons: Int = 0,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(32)
        buffer.put(TYPE_INJECT_TOUCH_EVENT.toByte())
        buffer.put(action.toByte())
        buffer.putLong(pointerId)
        buffer.putInt(x)
        buffer.putInt(y)
        buffer.putShort(screenWidth.coerceIn(0, 0xFFFF).toShort())
        buffer.putShort(screenHeight.coerceIn(0, 0xFFFF).toShort())
        buffer.putShort(floatToU16FixedPoint(pressure).toShort())
        buffer.putInt(actionButton)
        buffer.putInt(buttons)
        return buffer.array()
    }

    fun backOrScreenOn(action: Int): ByteArray =
        byteArrayOf(TYPE_BACK_OR_SCREEN_ON.toByte(), action.toByte())

    fun injectScroll(
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        hScroll: Float,
        vScroll: Float,
        buttons: Int = 0,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(21)
        buffer.put(TYPE_INJECT_SCROLL_EVENT.toByte())
        buffer.putInt(x)
        buffer.putInt(y)
        buffer.putShort(screenWidth.coerceIn(0, 0xFFFF).toShort())
        buffer.putShort(screenHeight.coerceIn(0, 0xFFFF).toShort())
        buffer.putShort(floatToI16FixedPoint(hScroll / 16f).toShort())
        buffer.putShort(floatToI16FixedPoint(vScroll / 16f).toShort())
        buffer.putInt(buttons)
        return buffer.array()
    }

    fun setClipboard(sequence: Long, text: String, paste: Boolean): ByteArray {
        val bytes = truncateUtf8(text, CLIPBOARD_TEXT_MAX_LENGTH)
        val buffer = ByteBuffer.allocate(1 + 8 + 1 + 4 + bytes.size)
        buffer.put(TYPE_SET_CLIPBOARD.toByte())
        buffer.putLong(sequence)
        buffer.put(if (paste) 1 else 0)
        buffer.putInt(bytes.size)
        buffer.put(bytes)
        return buffer.array()
    }

    fun setDisplayPower(on: Boolean): ByteArray =
        byteArrayOf(TYPE_SET_DISPLAY_POWER.toByte(), if (on) 1 else 0)

    fun rotateDevice(): ByteArray = byteArrayOf(TYPE_ROTATE_DEVICE.toByte())

    fun expandNotificationPanel(): ByteArray = byteArrayOf(TYPE_EXPAND_NOTIFICATION_PANEL.toByte())
    fun expandSettingsPanel(): ByteArray = byteArrayOf(TYPE_EXPAND_SETTINGS_PANEL.toByte())
    fun collapsePanels(): ByteArray = byteArrayOf(TYPE_COLLAPSE_PANELS.toByte())

    fun resetVideo(): ByteArray = byteArrayOf(TYPE_RESET_VIDEO.toByte())

    private fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return bytes
        var end = text.length
        while (end > 0) {
            val candidate = text.substring(0, end).toByteArray(Charsets.UTF_8)
            if (candidate.size <= maxBytes) return candidate
            end -= Character.charCount(text.codePointBefore(end))
        }
        return ByteArray(0)
    }

    private fun floatToU16FixedPoint(value: Float): Int {
        val clamped = value.coerceIn(0f, 1f)
        if (clamped >= 1f) return 0xFFFF
        return (clamped * 65536f).toInt().coerceIn(0, 0xFFFE)
    }

    private fun floatToI16FixedPoint(value: Float): Int {
        val clamped = value.coerceIn(-1f, 1f)
        if (clamped >= 1f) return 0x7FFF
        if (clamped <= -1f) return -0x8000
        val scaled = (clamped * 32768f).toInt()
        return scaled.coerceIn(-0x8000, 0x7FFE)
    }
}

/** Device messages sent by scrcpy-server back on the control socket. */
sealed interface DeviceMessage {
    data class Clipboard(val text: String) : DeviceMessage
    data class AckClipboard(val sequence: Long) : DeviceMessage
    data class UhidOutput(val id: Int, val data: ByteArray) : DeviceMessage
}

object DeviceMessageCodec {
    const val TYPE_CLIPBOARD = 0
    const val TYPE_ACK_CLIPBOARD = 1
    const val TYPE_UHID_OUTPUT = 2
    const val MAX_SIZE = 256 * 1024

    /** Returns null when the buffer does not yet contain a complete message. */
    fun decode(bytes: ByteArray): Pair<DeviceMessage, Int>? {
        if (bytes.isEmpty()) return null
        return when (bytes[0].toInt() and 0xFF) {
            TYPE_CLIPBOARD -> {
                if (bytes.size < 5) return null
                val length = ByteBuffer.wrap(bytes, 1, 4).order(ByteOrder.BIG_ENDIAN).int
                if (length < 0 || length > MAX_SIZE || bytes.size < 5 + length) return null
                val text = String(bytes, 5, length, Charsets.UTF_8)
                DeviceMessage.Clipboard(text) to (5 + length)
            }
            TYPE_ACK_CLIPBOARD -> {
                if (bytes.size < 9) return null
                val sequence = ByteBuffer.wrap(bytes, 1, 8).order(ByteOrder.BIG_ENDIAN).long
                DeviceMessage.AckClipboard(sequence) to 9
            }
            TYPE_UHID_OUTPUT -> {
                if (bytes.size < 5) return null
                val id = ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[2].toInt() and 0xFF)
                val size = ((bytes[3].toInt() and 0xFF) shl 8) or (bytes[4].toInt() and 0xFF)
                if (bytes.size < 5 + size) return null
                DeviceMessage.UhidOutput(id, bytes.copyOfRange(5, 5 + size)) to (5 + size)
            }
            else -> throw IllegalArgumentException("Unknown device message type: ${bytes[0]}")
        }
    }
}
