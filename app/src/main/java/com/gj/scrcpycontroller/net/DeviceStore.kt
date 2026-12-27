package com.gj.scrcpycontroller.net

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class SavedDevice(
    val host: String,
    val port: Int,
    val name: String,
) {
    val endpoint: String get() = "$host:$port"
}

data class LastEndpoint(
    val host: String,
    val port: Int,
)

data class LastUsbTarget(
    val vendorId: Int,
    val productId: Int,
)

private val Context.deviceDataStore: DataStore<Preferences> by preferencesDataStore(name = "devices")

class DeviceStore(context: Context) {
    private val appContext = context.applicationContext

    val devices: Flow<List<SavedDevice>> = appContext.deviceDataStore.data.map { prefs ->
        parseDevices(prefs[DEVICES_KEY].orEmpty())
    }

    val lastEndpoint: Flow<LastEndpoint?> = appContext.deviceDataStore.data.map { prefs ->
        val host = prefs[LAST_HOST_KEY].orEmpty()
        val port = prefs[LAST_PORT_KEY]?.toIntOrNull()
        if (host.isNotBlank() && port != null && port in 1..65535) LastEndpoint(host, port) else null
    }

    val lastUsbTarget: Flow<LastUsbTarget?> = appContext.deviceDataStore.data.map { prefs ->
        val vendor = prefs[LAST_USB_VENDOR_KEY]
        val product = prefs[LAST_USB_PRODUCT_KEY]
        if (vendor != null && product != null) LastUsbTarget(vendor, product) else null
    }

    suspend fun save(device: SavedDevice) {
        val cleanHost = device.host.trim()
        val cleanName = device.name.replace("|", " ").replace("\n", " ").trim()
            .ifBlank { cleanHost }
        appContext.deviceDataStore.edit { prefs ->
            val existing = parseDevices(prefs[DEVICES_KEY].orEmpty())
                .filterNot { it.host == cleanHost && it.port == device.port }
            val updated = existing + SavedDevice(cleanHost, device.port, cleanName)
            prefs[DEVICES_KEY] = encodeDevices(updated)
        }
    }

    suspend fun remove(host: String, port: Int) {
        appContext.deviceDataStore.edit { prefs ->
            val existing = parseDevices(prefs[DEVICES_KEY].orEmpty())
            prefs[DEVICES_KEY] = encodeDevices(existing.filterNot { it.host == host && it.port == port })
        }
    }

    suspend fun saveLastEndpoint(host: String, port: Int) {
        appContext.deviceDataStore.edit { prefs ->
            prefs[LAST_HOST_KEY] = host.trim()
            prefs[LAST_PORT_KEY] = port.toString()
        }
    }

    suspend fun saveLastUsbTarget(vendorId: Int, productId: Int) {
        appContext.deviceDataStore.edit { prefs ->
            prefs[LAST_USB_VENDOR_KEY] = vendorId
            prefs[LAST_USB_PRODUCT_KEY] = productId
        }
    }

    private fun encodeDevices(devices: List<SavedDevice>): Set<String> =
        devices.map { device ->
            "${device.host.replace("|", "")}|${device.port}|${device.name.replace("|", " ")}"
        }.toSet()

    private fun parseDevices(entries: Set<String>): List<SavedDevice> =
        entries.mapNotNull { entry ->
            val parts = entry.split("|", limit = 3)
            if (parts.size != 3) return@mapNotNull null
            val port = parts[1].toIntOrNull() ?: return@mapNotNull null
            if (parts[0].isBlank() || port !in 1..65535) return@mapNotNull null
            SavedDevice(parts[0], port, parts[2].ifBlank { parts[0] })
        }.sortedBy { it.name.lowercase() }

    companion object {
        private val DEVICES_KEY = stringSetPreferencesKey("saved_devices")
        private val LAST_HOST_KEY = stringPreferencesKey("last_host")
        private val LAST_PORT_KEY = stringPreferencesKey("last_port")
        private val LAST_USB_VENDOR_KEY = intPreferencesKey("last_usb_vendor")
        private val LAST_USB_PRODUCT_KEY = intPreferencesKey("last_usb_product")
    }
}
