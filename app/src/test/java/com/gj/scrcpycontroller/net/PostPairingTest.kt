package com.gj.scrcpycontroller.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostPairingTest {
    @Test
    fun acceptsServiceOnPairedHost() {
        assertTrue(matchesPairedHost("192.168.1.42", "192.168.1.42"))
        assertTrue(matchesPairedHost(" 192.168.1.42 ", "192.168.1.42"))
        assertTrue(matchesPairedHost("FE80::1", "fe80::1"))
        assertTrue(matchesPairedHost("[fe80::1]", "fe80::1"))
    }

    @Test
    fun rejectsServiceOnAnotherHost() {
        assertFalse(matchesPairedHost("192.168.1.43", "192.168.1.42"))
        assertFalse(matchesPairedHost("192.168.1.420", "192.168.1.42"))
        assertFalse(matchesPairedHost(null, "192.168.1.42"))
        assertFalse(matchesPairedHost("", "192.168.1.42"))
        assertFalse(matchesPairedHost("192.168.1.42", " "))
    }
}
