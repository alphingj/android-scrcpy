package com.gj.scrcpycontroller.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WirelessCommandsTest {
    @Test
    fun prefersRouteSourceAddress() {
        val output = """
            default via 192.168.1.1 dev wlan0 proto dhcp src 192.168.1.23 metric 600
            192.168.1.0/24 dev wlan0 proto kernel scope link src 192.168.1.23
            inet 10.0.0.5/24 brd 10.0.0.255 scope global wlan0
        """.trimIndent()
        assertEquals("192.168.1.23", WirelessCommands.parseTargetIpv4(output))
    }

    @Test
    fun fallsBackToInetAddressAndRejectsLoopback() {
        val output = "inet 127.0.0.1/8 scope host lo\n    inet 192.168.43.88/24 brd 192.168.43.255 scope global wlan0"
        assertEquals("192.168.43.88", WirelessCommands.parseTargetIpv4(output))
    }

    @Test
    fun handlesEmptyOrLinkLocal() {
        assertNull(WirelessCommands.parseTargetIpv4(""))
        assertNull(WirelessCommands.parseTargetIpv4("inet 169.254.10.2/16"))
    }
}
