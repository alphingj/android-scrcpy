package com.gj.scrcpycontroller.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class QrPairingTest {
    @Test
    fun createsAospCompatibleQrPayload() {
        val offer = QrPairingOfferFactory.create(Random(1234L))

        assertTrue(offer.serviceName.matches(Regex("studio-[A-Za-z0-9]{10}")))
        assertTrue(offer.password.matches(Regex("[A-Za-z0-9]{16}")))
        assertEquals(
            "WIFI:T:ADB;S:${offer.serviceName};P:${offer.password};;",
            offer.payload,
        )
    }

    @Test
    fun generatedOffersAreUsableInQrFieldsWithoutEscaping() {
        val seen = mutableSetOf<String>()
        val random = Random(42L)
        repeat(50) {
            val offer = QrPairingOfferFactory.create(random)
            assertEquals("studio-", offer.serviceName.take(7))
            assertEquals(17, offer.serviceName.length)
            assertEquals(16, offer.password.length)
            for (field in listOf(offer.serviceName, offer.password)) {
                for (ch in listOf(';', '\\', ':', ',', '"')) {
                    assertTrue(ch !in field)
                }
            }
            seen += offer.offerKey()
        }
        assertTrue(seen.size > 45)
    }

    private fun QrPairingOffer.offerKey() = "$serviceName\u0000$password"

    @Test
    fun randomSourceChangesCredentials() {
        val first = QrPairingOfferFactory.create(Random(1L))
        val second = QrPairingOfferFactory.create(Random(2L))
        assertNotEquals(first, second)
    }
}
