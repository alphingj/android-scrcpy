package com.gj.scrcpycontroller.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.gj.scrcpy.adb.AdbKey
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the ADB RSA private key in app-private storage, encrypted with an
 * AES-GCM key held by Android Keystore. The app has allowBackup=false and
 * excludes all domains from backup and device transfer.
 */
class AdbKeyStore(private val context: Context) {
    private val keyFile = File(context.filesDir, KEY_FILE_NAME)

    @Synchronized
    fun getOrCreateKey(): AdbKey {
        if (keyFile.exists()) {
            runCatching { return loadKey() }
            runCatching { keyFile.delete() }
        }
        val key = AdbKey.generate()
        saveKey(key)
        return key
    }

    private fun loadKey(): AdbKey {
        val raw = keyFile.readBytes()
        require(raw.size > 2) { "Encrypted ADB key file is too short" }
        val ivLength = raw[0].toInt() and 0xFF
        require(ivLength in 1..32 && raw.size > 1 + ivLength) { "Invalid IV length in ADB key file" }
        val iv = raw.copyOfRange(1, 1 + ivLength)
        val ciphertext = raw.copyOfRange(1 + ivLength, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateWrapperKey(), GCMParameterSpec(128, iv))
        val pkcs8 = cipher.doFinal(ciphertext)
        return AdbKey.fromPkcs8(pkcs8)
    }

    private fun saveKey(key: AdbKey) {
        val pkcs8 = key.privateKey.encoded
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrapperKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(pkcs8)
        val output = ByteArray(1 + iv.size + ciphertext.size)
        output[0] = iv.size.toByte()
        System.arraycopy(iv, 0, output, 1, iv.size)
        System.arraycopy(ciphertext, 0, output, 1 + iv.size, ciphertext.size)
        val temp = File(keyFile.parentFile, "$KEY_FILE_NAME.tmp")
        temp.writeBytes(output)
        if (!temp.renameTo(keyFile)) {
            keyFile.writeBytes(output)
            temp.delete()
        }
    }

    private fun getOrCreateWrapperKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(WRAPPER_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            WRAPPER_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val KEY_FILE_NAME = "adb_key.enc"
        private const val WRAPPER_ALIAS = "scrcpy_adb_key_wrapper"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
