package com.gj.scrcpycontroller.net

import com.gj.scrcpy.adb.AdbCertificate
import com.gj.scrcpy.adb.AdbKey
import org.conscrypt.Conscrypt
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/** TLS 1.3 client setup for ADB STLS and wireless-debugging pairing. */
object AdbTls {
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun context(key: AdbKey): SSLContext {
        val context = SSLContext.getInstance("TLS", Conscrypt.newProvider())
        context.init(
            arrayOf<KeyManager>(AdbKeyManager(key)),
            arrayOf<TrustManager>(trustAll),
            SecureRandom(),
        )
        return context
    }

    fun upgrade(socket: Socket, host: String, port: Int, key: AdbKey, protocols: Array<String>? = null): SSLSocket {
        val ssl = context(key).socketFactory.createSocket(socket, host, port, true) as SSLSocket
        ssl.useClientMode = true
        if (protocols != null) ssl.enabledProtocols = protocols
        ssl.soTimeout = 15_000
        ssl.startHandshake()
        return ssl
    }

    private class AdbKeyManager(private val key: AdbKey) : X509KeyManager {
        private val alias = "adbkey"
        private val chain: Array<X509Certificate> by lazy { arrayOf(AdbCertificate.createSelfSigned(key)) }

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(alias)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String = alias
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == this.alias) chain else null
        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == this.alias) key.privateKey else null
    }
}
