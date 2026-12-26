package com.gj.scrcpycontroller.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.gj.scrcpy.adb.AdbException
import com.gj.scrcpy.adb.AdbTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

object UsbAdb {
    const val ADB_CLASS = 0xFF
    const val ADB_SUBCLASS = 0x42
    const val ADB_PROTOCOL = 0x01

    fun isAdbDevice(device: UsbDevice): Boolean = findAdbInterface(device) != null

    fun findAdbInterface(device: UsbDevice): UsbInterface? {
        for (index in 0 until device.interfaceCount) {
            val intf = device.getInterface(index)
            if (intf.interfaceClass == ADB_CLASS &&
                intf.interfaceSubclass == ADB_SUBCLASS &&
                intf.interfaceProtocol == ADB_PROTOCOL
            ) {
                return intf
            }
        }
        return null
    }

    fun open(usbManager: UsbManager, device: UsbDevice): UsbAdbTransport {
        val intf = findAdbInterface(device)
            ?: throw AdbException("No ADB USB interface found on target (expected class FF/42/01).")
        if (!usbManager.hasPermission(device)) {
            throw AdbException("USB permission has not been granted for the target.")
        }

        var inEndpoint: UsbEndpoint? = null
        var outEndpoint: UsbEndpoint? = null
        for (index in 0 until intf.endpointCount) {
            val endpoint = intf.getEndpoint(index)
            if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                inEndpoint = endpoint
            } else if (endpoint.direction == UsbConstants.USB_DIR_OUT) {
                outEndpoint = endpoint
            }
        }
        if (inEndpoint == null || outEndpoint == null) {
            throw AdbException("ADB USB interface is missing bulk IN/OUT endpoints.")
        }

        val connection = usbManager.openDevice(device)
            ?: throw AdbException("Could not open USB device. Reconnect the OTG cable and retry.")
        if (!connection.claimInterface(intf, true)) {
            connection.close()
            throw AdbException("Could not claim the ADB USB interface.")
        }
        return UsbAdbTransport(
            usbManager = usbManager,
            deviceName = device.deviceName,
            connection = connection,
            intf = intf,
            inEndpoint = inEndpoint,
            outEndpoint = outEndpoint,
        )
    }
}

class UsbAdbTransport(
    private val usbManager: UsbManager,
    private val deviceName: String,
    private val connection: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AdbTransport {
    private val closed = AtomicBoolean(false)

    override val isOpen: Boolean get() = !closed.get() && isDevicePresent()

    override suspend fun readFully(buffer: ByteArray): Boolean = withContext(ioDispatcher) {
        var offset = 0
        while (offset < buffer.size) {
            if (closed.get() || !isDevicePresent()) return@withContext false
            val count = connection.bulkTransfer(
                inEndpoint,
                buffer,
                offset,
                minOf(buffer.size - offset, MAX_BULK_TRANSFER_BYTES),
                READ_TIMEOUT_MS,
            )
            if (count < 0) {
                if (closed.get() || !isDevicePresent()) return@withContext false
                continue
            }
            if (count == 0) continue
            offset += count
        }
        true
    }

    override suspend fun write(data: ByteArray) = withContext(ioDispatcher) {
        if (closed.get()) throw IOException("USB transport is closed")
        var offset = 0
        while (offset < data.size) {
            val count = connection.bulkTransfer(
                outEndpoint,
                data,
                offset,
                minOf(data.size - offset, MAX_BULK_TRANSFER_BYTES),
                WRITE_TIMEOUT_MS,
            )
            if (count <= 0) {
                throw IOException("USB bulk write failed ($count)")
            }
            offset += count
        }
    }

    override suspend fun close() {
        if (closed.compareAndSet(false, true)) {
            withContext(ioDispatcher) {
                runCatching { connection.releaseInterface(intf) }
                runCatching { connection.close() }
            }
        }
    }

    private fun isDevicePresent(): Boolean =
        usbManager.deviceList.values.any { it.deviceName == deviceName }

    companion object {
        // usbfs truncates or rejects bulk transfers larger than this on some kernels.
        private const val MAX_BULK_TRANSFER_BYTES = 16 * 1024
        private const val READ_TIMEOUT_MS = 1_000
        private const val WRITE_TIMEOUT_MS = 5_000
    }
}
