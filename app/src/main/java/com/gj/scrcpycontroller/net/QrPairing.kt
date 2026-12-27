package com.gj.scrcpycontroller.net

import java.security.SecureRandom
import java.util.Random

/**
 * Credentials shown in the controller's pairing QR code. The target phone's
 * "Pair device with QR code" scanner reads this payload, starts a pairing
 * server named [serviceName] with [password], and advertises it over mDNS.
 */
data class QrPairingOffer(
    val serviceName: String,
    val password: String,
) {
    val payload: String = "WIFI:T:ADB;S:$serviceName;P:$password;;"
}

object QrPairingOfferFactory {
    // AOSP's ADB QR flow uses instance names shaped like "studio-<random>".
    private const val SERVICE_PREFIX = "studio-"
    private const val SERVICE_SUFFIX_LENGTH = 10
    private const val PASSWORD_LENGTH = 16
    private const val ALPHABET =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    fun create(random: Random = SecureRandom()): QrPairingOffer = QrPairingOffer(
        serviceName = SERVICE_PREFIX + randomToken(random, SERVICE_SUFFIX_LENGTH),
        password = randomToken(random, PASSWORD_LENGTH),
    )

    private fun randomToken(random: Random, length: Int): String = buildString(length) {
        repeat(length) {
            append(ALPHABET[random.nextInt(ALPHABET.length)])
        }
    }
}
